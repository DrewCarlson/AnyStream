/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import anystream.client.AnyStreamClient
import anystream.client.SkipMode
import anystream.client.downloads.Downloads
import anystream.client.together.connectPlayer
import anystream.models.MediaLinkId
import anystream.models.MediaMarkerType
import anystream.models.UserListId
import anystream.models.api.TvPlayback
import anystream.models.api.toPlayedItem
import anystream.presentation.downloads.toMediaItem
import anystream.presentation.media.MediaCardModel
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.STILL_WATCHING
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.presentation.player.StillWatching
import anystream.presentation.player.UpNextOffer
import anystream.presentation.player.VideoPlayerModel
import anystream.presentation.player.findAdjacentEpisodes
import anystream.presentation.player.findAdjacentTitles
import anystream.presentation.player.findContinueWatching
import anystream.presentation.player.subtitle
import anystream.presentation.player.title
import anystream.presentation.player.upNextCards
import anystream.presentation.problem.ProblemTarget
import anystream.presentation.problem.produceProblemForm
import anystream.presentation.subtitles.SubtitleFinderModel
import anystream.presentation.subtitles.produceSubtitleFinder
import anystream.ui.LocalAppGraph
import anystream.ui.problem.ProblemDialog
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.together.PlayOffer
import anystream.ui.together.TogetherSheet
import anystream.ui.util.BackHandler
import anystream.ui.util.ComposePlatform
import anystream.ui.util.EnableFullscreen
import anystream.ui.util.FocusRings
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.PLAYER_CONTROLS_VISIBILITY
import anystream.ui.util.asImageProvider
import anystream.ui.util.composePlatform
import anystream.ui.util.isScreenReaderOn
import anystream.ui.util.isTelevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes

/** After seeking with a key. */
private const val POSITION_VISIBILITY = 2 * 1000L

/** Tapping again meanwhile seeks further. It is longer than [KEY_SEEK_DELAY]. */
private const val TAP_SEEK_VISIBILITY = 800L

/** A channel can be off air for the whole night. */
private val MAX_AWAKE_WAIT = 15.minutes

private const val ARTWORK_WIDTH = 600

private enum class Controls { NONE, POSITION, ALL }

/** @property steps how often the position was moved since the hint appeared. */
internal data class TapSeek(
    val isForward: Boolean,
    val steps: Int,
)

@Composable
internal fun VideoPlayer(
    model: VideoPlayerModel,
    modifier: Modifier = Modifier,
) {
    val castStatus = LocalAppGraph.current.castDevices
        ?.status
        ?.collectAsState()
        ?.value ?: CastStatus()
    val isChannel = model.airing != null
    val handover = remember(model.playlistId, isChannel) { PlayerHandover() }
    // Leaving a playlist or a channel for something else needs another view model, and a TV another player.
    key(model.playlistId, castStatus.isConnected, isChannel) {
        VideoPlayerContent(model, castStatus, handover, modifier)
    }
}

@Composable
private fun VideoPlayerContent(
    model: VideoPlayerModel,
    castStatus: CastStatus,
    handover: PlayerHandover,
    modifier: Modifier = Modifier,
) {
    val appGraph = LocalAppGraph.current
    // Scoped to this screen so leaving it disposes the player, but config changes do not.
    val viewModelStoreOwner = rememberViewModelStoreOwner()
    val playerViewModel = viewModel(viewModelStoreOwner) {
        val client = appGraph.client
        val images = client.asImageProvider()
        val stillWatching = StillWatching(isOn = { client.playbackPreferences.asksIfStillWatching })
        PlayerViewModel(
            playerHandle = appGraph.playerHandle(),
            loadMedia = { client.loadPlayedMedia(it, model.playlistId, model.downloads) },
            findArtworkUrl = {
                val id = it.rootMetadataId ?: it.mediaId
                // Another device can't open a picture that is stored here.
                val downloads = model.downloads.takeUnless { castStatus.isConnected }
                downloads?.findArtworkUrl("poster", id) ?: images.url("poster", id, ARTWORK_WIDTH)
            },
            findContinueWatching = { client.library.findContinueWatching(it?.mediaId) },
            // The user can change a playlist meanwhile.
            reloadEpisodes = model.playlistId?.let { playlistId ->
                { id, media -> client.playlists.findAdjacentTitles(playlistId, id, media.item?.mediaId, media.episodes) }
            },
            stillWatching = stillWatching,
            // The others are still awake.
            onSleep = client.together::leaveGroup,
            connect = { connected ->
                coroutineScope {
                    launch { client.together.commands.collect { stillWatching.onInput() } }
                    client.together.connectPlayer(connected.asConnectedPlayer())
                }
            },
            findCinemaVideos = { id ->
                // Downloads start without the server, and a group is at the same position.
                val isDownloaded = model.downloads
                    ?.items
                    ?.value
                    .orEmpty()
                    .any { it.mediaLinkId == id }
                if (isDownloaded || client.together.group.value != null) emptyList() else client.cinema.findVideos(id)
            },
            channels = client.liveTv.asChannelSource().takeIf { model.airing != null },
        )
    }
    val playerHandle = playerViewModel.playerHandle
    val channel = playerViewModel.channel

    SideEffect {
        playerViewModel.onPlayEpisode = model.onPlayEpisode
        playerViewModel.onClose = model.onClose
        channel?.onTune = model.onTune
    }
    LaunchedEffect(model.mediaLinkId, model.airing) {
        val airing = model.airing
        val position = handover.take(model.mediaLinkId)
        if (channel != null && airing != null) {
            channel.watch(airing, position)
        } else {
            playerViewModel.load(model.mediaLinkId, model.startAt, position)
        }
    }
    LifecycleStartEffect(channel) {
        channel?.onVisible()
        onStopOrDispose { channel?.onHidden() }
    }
    DisposableEffect(playerHandle) {
        onDispose { handover.leave(playerHandle) }
    }
    val castTargets = appGraph.castDevices
        ?.targets
        ?.collectAsStateWithLifecycle(emptyList())
        ?.value
        .orEmpty()
    var isCastOpen by remember { mutableStateOf(false) }

    var problem by remember { mutableStateOf<ProblemTarget?>(null) }
    val showsRings = LocalKeyFocus.current.isShown
    produceProblemForm(appGraph.client, problem, onDismiss = { problem = null })?.let {
        FocusRings(showsRings) { ProblemDialog(it) }
    }

    val intro = playerViewModel.intro
    val introVideo = intro.current
    // Neither the intro nor its end has anything to do with what follows the movie.
    val introOffer = remember(introVideo) { UpNextOffer() }
    // The next program starts before the navigation knows it.
    val airing = channel?.playback ?: model.airing
    val playedId = introVideo?.mediaLinkId ?: airing?.file ?: model.mediaLinkId
    val media = playerViewModel.media
    var isTogetherOpen by remember { mutableStateOf(false) }
    val isConnected by appGraph.client.together.isConnected
        .collectAsState()
    // Nothing may open the player again after that.
    val close = {
        channel?.stop()
        model.onClose()
    }
    PlayerScreen(
        channel = channel,
        playerHandle = playerHandle,
        mediaLinkId = playedId,
        title = when {
            introVideo != null -> introVideo.title
            airing != null -> airing.channel.name
            else -> media.item?.contentTitle
        },
        subtitle = when {
            introVideo != null -> {
                introVideo.subtitle
            }

            airing != null -> {
                listOfNotNull(airing.airing.title, airing.airing.episode).joinToString(" · ")
            }

            else -> {
                media.item
                    ?.subtitles
                    ?.joinToString(" · ")
                    ?.ifEmpty { null }
            }
        },
        episodes = if (introVideo != null) AdjacentEpisodes() else media.episodes,
        onClose = close,
        onPlayEpisode = playerViewModel::playEpisode,
        onPlayOther = model.onPlayOther,
        onStartNext = playerViewModel::startNextEpisode,
        onInput = playerViewModel.stillWatching::onInput,
        modifier = modifier,
        continueWatching = if (introVideo != null) emptyList() else playerViewModel.continueWatching,
        sleepTimer = playerViewModel.sleepTimer,
        nextOffer = if (introVideo != null) introOffer else playerViewModel.nextOffer,
        skipMode = remember(playedId, airing) {
            if (introVideo != null) {
                SkipMode.OFF
            } else {
                appGraph.client.playbackPreferences.skipMode
                    .on(airing)
            }
        },
        subtitleFinder = { onDone ->
            produceSubtitleFinder(appGraph.client.subtitles, playedId, playerHandle::sessionToken) { track, token ->
                playerHandle.addSubtitleTrack(track, token)
                onDone()
            }
        },
        onShowDevices = if (airing == null && isConnected && introVideo == null) ({ isTogetherOpen = true }) else null,
        onShowCast = if (castTargets.isNotEmpty() || castStatus.isConnected) ({ isCastOpen = true }) else null,
        isCasting = castStatus.isConnected,
        subtitleLook = rememberSubtitleLook(appGraph.client.playbackPreferences.subtitles),
        onReportProblem = {
            playerHandle.pause()
            problem = ProblemTarget(mediaLinkId = playedId, position = playerHandle.progressFlow.value)
        }.takeIf { introVideo == null },
        intro = intro.takeIf { introVideo != null },
    ) {
        PlatformVideoPlayer(playerHandle = playerHandle, modifier = Modifier.fillMaxSize())
    }
    appGraph.castDevices?.takeIf { isCastOpen }?.let { cast ->
        CastSheet(
            targets = castTargets,
            status = castStatus,
            onConnect = cast::connect,
            onDisconnect = cast::disconnect,
            onDismiss = { isCastOpen = false },
        )
    }
    if (isTogetherOpen) {
        FocusRings(showsRings) {
            TogetherSheet(
                client = appGraph.client,
                offer = PlayOffer(
                    mediaLinkId = model.mediaLinkId,
                    // Until the duration is known, the player hasn't been told where to start.
                    position = { playerHandle.position.takeIf { playerHandle.durationFlow.value > ZERO } },
                    onMoved = model.onClose,
                ),
                onDismiss = { isTogetherOpen = false },
            )
        }
    }
}

/** Whoever is ahead of a channel would only wait for its next program. */
internal fun SkipMode.on(playback: TvPlayback?): SkipMode =
    if (this == SkipMode.AUTOMATIC && playback != null && playback.airing.end > playback.now) SkipMode.BUTTON else this

/**
 * @param onStartNext plays the next episode without the user.
 * @param onInput whenever the user does something with the player.
 * @param continueWatching what else can be watched next.
 * @param subtitleFinder calls `onDone` when it has added subtitles.
 * @param onShowDevices for other players and users, null when the server doesn't know them.
 * @param onShowCast to play on a TV, null when there is none.
 * @param isCasting whether a TV shows the picture, so this screen can turn off.
 * @param hasCenteredButtons for fingers, otherwise the buttons are below the position.
 * @param intro while something plays before the movie.
 * @param channel while a channel is played, which decides what follows.
 * @param insets what the controls keep away from, like a camera cutout.
 * @param picture draws what [playerHandle] plays.
 */
@Composable
internal fun PlayerScreen(
    playerHandle: PlayerHandle,
    mediaLinkId: MediaLinkId,
    title: String?,
    episodes: AdjacentEpisodes,
    onClose: () -> Unit,
    onPlayEpisode: (MediaLinkId) -> Unit,
    onPlayOther: (MediaLinkId) -> Unit,
    sleepTimer: SleepTimer,
    nextOffer: UpNextOffer,
    modifier: Modifier = Modifier,
    onStartNext: (MediaLinkId) -> Unit = onPlayEpisode,
    onInput: () -> Unit = {},
    subtitle: String? = null,
    continueWatching: List<MediaCardModel> = emptyList(),
    skipMode: SkipMode = SkipMode.BUTTON,
    subtitleFinder: @Composable (onDone: () -> Unit) -> SubtitleFinderModel = { SubtitleFinderModel() },
    onShowDevices: (() -> Unit)? = null,
    onShowCast: (() -> Unit)? = null,
    isCasting: Boolean = false,
    subtitleLook: SubtitleLook = SubtitleLook(),
    onReportProblem: (() -> Unit)? = null,
    intro: CinemaIntro? = null,
    isTelevision: Boolean = isTelevision(),
    isScreenReaderOn: Boolean = isScreenReaderOn(),
    hasCenteredButtons: Boolean = !isTelevision && composePlatform != ComposePlatform.DESKTOP,
    insets: WindowInsets = WindowInsets.safeDrawing,
    channel: ChannelPlayer? = null,
    picture: @Composable () -> Unit,
) {
    var requestedControls by remember { mutableStateOf(Controls.ALL) }
    // Changes whenever the user does something, so the controls stay longer.
    var interactions by remember { mutableIntStateOf(0) }
    // Then something always needs the focus.
    var usesKeys by remember { mutableStateOf(isTelevision) }
    var isFullscreen by remember { mutableStateOf(false) }
    var isChoosingTracks by remember { mutableStateOf(false) }
    var isFindingSubtitles by remember(mediaLinkId) { mutableStateOf(false) }
    var isChoosingChapter by remember(mediaLinkId) { mutableStateOf(false) }
    var dragged by remember { mutableStateOf<Float?>(null) }
    val prompt = remember { PromptState() }
    val keySeek = remember(mediaLinkId) { KeySeek() }
    var tapSeek by remember(mediaLinkId) { mutableStateOf<TapSeek?>(null) }
    var pointerType by remember { mutableStateOf(PointerType.Unknown) }
    val tracks by playerHandle.tracksFlow.collectAsState()
    val qualities by playerHandle.qualitiesFlow.collectAsState()
    val isNightModeOn by playerHandle.nightModeFlow.collectAsState()
    val audioDelay by playerHandle.audioDelayFlow.collectAsState()
    val speed by playerHandle.speedFlow.collectAsState()
    val sleep by sleepTimer.state.collectAsState()
    val isPlaying by playerHandle.playWhenReadyFlow.collectAsState()
    val isInterrupted by playerHandle.isInterruptedFlow.collectAsState()
    val playerState by playerHandle.stateFlow.collectAsState()
    val duration by playerHandle.durationFlow.collectAsState()
    val errorMessage by playerHandle.errorMessageFlow.collectAsState()
    val isInPictureInPicture by playerHandle.isInPictureInPicture.collectAsState()
    val hasEnded = playerState == PlayerHandle.State.ENDED
    val isChannelAsking = channel?.isAsking == true
    val isWaiting = isPlaying && channel?.isWaiting == true
    val isWaitingLong by produceState(false, isWaiting) {
        value = false
        if (isWaiting) {
            delay(MAX_AWAKE_WAIT)
            value = true
        }
    }
    val keepsAwake = keepsScreenOn(isPlaying, isInterrupted, playerState, isCasting, isWaiting = isWaiting && !isWaitingLong)
    val hasPanel = isChoosingTracks || errorMessage != null || isChannelAsking
    val upNext = remember(episodes.next, continueWatching) { upNextCards(episodes.next, continueWatching) }
    val isUpNext = nextOffer.isVisible && (episodes.next != null || upNext.isNotEmpty()) && !hasPanel && !isInPictureInPicture
    // A space bar that has just paused the video must not press what appears.
    var usesKeysForUpNext by remember(isUpNext) { mutableStateOf(isTelevision) }
    val controls = when {
        hasPanel || isUpNext || isInPictureInPicture -> Controls.NONE
        isScreenReaderOn -> Controls.ALL
        else -> requestedControls
    }
    // The position moves out of the picture without the buttons.
    var areButtonsVisible by remember { mutableStateOf(true) }
    if (controls != Controls.NONE) areButtonsVisible = controls == Controls.ALL
    // Read as late as possible, it changes with every move of a finger.
    val scrubbed = { dragged ?: keySeek.target?.takeIf { duration.isPositive() }?.let { (it / duration).toFloat() } }

    EnableFullscreen(isUserRequested = isFullscreen, areControlsVisible = controls == Controls.ALL)

    // The system can pause it too, and a picture that only stands still would look broken.
    LaunchedEffect(hasEnded, isPlaying) {
        if (hasEnded || !isPlaying) requestedControls = Controls.ALL
    }

    val currentOnInput by rememberUpdatedState(onInput)
    LaunchedEffect(Unit) {
        // Nothing has to be composed again for every move of the mouse.
        snapshotFlow { interactions }.collect { if (it > 0) currentOnInput() }
    }

    val isScrubbing by remember(keySeek) { derivedStateOf { dragged != null || keySeek.target != null } }
    LaunchedEffect(requestedControls, isPlaying, hasEnded, isScrubbing, hasPanel, prompt.isHovered) {
        val time = when {
            // Its buttons would move away from the mouse.
            isScrubbing || hasPanel || prompt.isHovered -> return@LaunchedEffect

            requestedControls == Controls.POSITION -> POSITION_VISIBILITY

            requestedControls == Controls.ALL && isPlaying && !hasEnded -> PLAYER_CONTROLS_VISIBILITY

            else -> return@LaunchedEffect
        }
        snapshotFlow { interactions }.collectLatest {
            delay(time)
            requestedControls = Controls.NONE
        }
    }

    LaunchedEffect(keySeek, keySeek.presses) {
        if (keySeek.target != null) {
            delay(KEY_SEEK_DELAY)
            keySeek.take()?.let(playerHandle::seekByUser)
        }
    }

    LaunchedEffect(tapSeek) {
        if (tapSeek != null) {
            delay(TAP_SEEK_VISIBILITY)
            tapSeek = null
        }
    }

    val focusManager = LocalFocusManager.current
    val focus = remember { PlayerFocusState() }
    val pictureFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    var isPlayFocusRequested by remember { mutableStateOf(false) }
    // What had the focus was removed. Without any focus no key would arrive.
    LaunchedEffect(focus.isLost) {
        if (focus.isLost) pictureFocus.requestFocus()
    }
    LaunchedEffect(controls) {
        // They still have it while they move out of the picture.
        if (controls != Controls.ALL && focus.isInControls) pictureFocus.requestFocus()
    }
    LaunchedEffect(prompt.isShown) {
        // Its buttons still have it while they fade out.
        if (!prompt.isShown && focus.isInPrompt) pictureFocus.requestFocus()
    }
    LaunchedEffect(isPlayFocusRequested, controls) {
        if (isPlayFocusRequested && controls == Controls.ALL) {
            playFocus.requestFocus()
            isPlayFocusRequested = false
        }
    }

    fun closeOptions() {
        isChoosingTracks = false
        // A key can open them while the controls are hidden.
        isPlayFocusRequested = usesKeys && requestedControls == Controls.ALL
    }

    // A swipe on a phone or a click means to leave the player, keys go back step by step.
    val canHideControls = usesKeys && controls == Controls.ALL && !hasEnded && !isScreenReaderOn

    fun goBack() {
        when {
            isChoosingTracks && isFindingSubtitles -> isFindingSubtitles = false
            isChoosingTracks && isChoosingChapter -> isChoosingChapter = false
            isChoosingTracks -> closeOptions()
            isFullscreen -> isFullscreen = false
            canHideControls -> requestedControls = Controls.NONE
            else -> onClose()
        }
    }

    // Devices don't report every way to go back as a key.
    BackHandler(enabled = isFullscreen || canHideControls, onBack = { goBack() })

    fun moveKeySeek(
        isForward: Boolean,
        isRepeat: Boolean = false,
    ) = keySeek.move(isForward, isRepeat, playerHandle.progressFlow.value, playerHandle.durationFlow.value)

    /** @return false when the player isn't asking whether to play it. */
    fun playNextWhenAsked(): Boolean {
        if (channel?.isAsking == true) {
            channel.goLive()
            return true
        }
        val next = episodes.next?.takeIf { nextOffer.isAsking } ?: return false
        onPlayEpisode(next.mediaLinkId)
        return true
    }

    fun skip(isForward: Boolean) =
        when {
            // The keys have just chosen a position.
            keySeek.target != null -> moveKeySeek(isForward)

            isForward -> playerHandle.skipForward()

            else -> playerHandle.skipBackward()
        }

    fun onAction(
        action: PlayerAction,
        isRepeat: Boolean,
    ) {
        when (action) {
            PlayerAction.TOGGLE_PLAYING -> {
                if (playNextWhenAsked()) return
                // Confirms a position that was just chosen.
                keySeek.take()?.let { return playerHandle.seekByUser(it) }
                playerHandle.togglePlayingOrReplay()
                if (!playerHandle.playWhenReadyFlow.value) requestedControls = Controls.ALL
            }

            PlayerAction.PLAY -> {
                if (!playNextWhenAsked()) playerHandle.playOrReplay()
            }

            PlayerAction.PAUSE -> {
                playerHandle.pause()
                requestedControls = Controls.ALL
            }

            PlayerAction.BACKWARD, PlayerAction.FORWARD -> {
                moveKeySeek(isForward = action == PlayerAction.FORWARD, isRepeat)
                if (requestedControls == Controls.NONE) requestedControls = Controls.POSITION
            }

            PlayerAction.PREVIOUS_EPISODE -> {
                if (channel != null) channel.switch(-1) else episodes.previous?.let { onPlayEpisode(it.mediaLinkId) }
            }

            PlayerAction.NEXT_EPISODE -> {
                when {
                    intro != null -> intro.skip()
                    channel != null -> channel.switch(1)
                    else -> episodes.next?.let { onPlayEpisode(it.mediaLinkId) }
                }
            }

            PlayerAction.SHOW_CONTROLS -> {
                requestedControls = Controls.ALL
                isPlayFocusRequested = true
            }

            PlayerAction.SHOW_OPTIONS -> {
                usesKeys = true
                isChoosingTracks = true
            }

            PlayerAction.TOGGLE_FULLSCREEN -> {
                isFullscreen = !isFullscreen
            }

            PlayerAction.BACK -> {
                goBack()
            }

            PlayerAction.CLOSE -> {
                onClose()
            }
        }
    }

    /** @param side of the picture, below zero for the left and above zero for the right third. */
    fun onTap(
        side: Int,
        isDouble: Boolean,
    ) {
        val isForward = side > 0
        val running = tapSeek?.takeIf { side != 0 && it.isForward == isForward }
        when {
            isDouble && pointerType == PointerType.Mouse -> {
                isFullscreen = !isFullscreen
            }

            side != 0 && (isDouble || running != null) && !hasPanel -> {
                // The first tap of a pair counts as well while the hint is shown.
                val steps = if (isDouble && running != null) 2 else 1
                repeat(steps) { moveKeySeek(isForward) }
                if (keySeek.target == null) return
                tapSeek = TapSeek(isForward, (running?.steps ?: 0) + steps)
                if (requestedControls == Controls.NONE) requestedControls = Controls.POSITION
            }

            else -> {
                requestedControls = if (requestedControls == Controls.ALL) Controls.NONE else Controls.ALL
            }
        }
    }

    var playerCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var smallPicture by remember { mutableStateOf<Rect?>(null) }

    // References to functions in here equal each other, whatever they have captured.
    val currentOnAction by rememberUpdatedState { action: PlayerAction, isRepeat: Boolean -> onAction(action, isRepeat) }
    val currentOnTap by rememberUpdatedState { side: Int, isDouble: Boolean -> onTap(side, isDouble) }
    val keys = remember { PlayerKeys { action, isRepeat -> currentOnAction(action, isRepeat) } }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPlaced { playerCoordinates = it }
            .focusRequester(pictureFocus)
            .onFocusChanged(focus::onPlayerFocusChanged)
            .onPreviewKeyEvent { event ->
                val isSpaceOnPicture = event.key == Key.Spacebar && focus.current == PlayerFocus.PLAYER
                if (event.key.isNavigation) {
                    usesKeys = true
                    if (isUpNext && !isSpaceOnPicture) usesKeysForUpNext = true
                }
                interactions++
                val target = when {
                    hasPanel || (isUpNext && !isSpaceOnPicture) -> PlayerFocus.PANEL

                    // The arrows reach everything around the button, too.
                    controls == Controls.ALL && focus.isInPrompt && !prompt.hasTakenFocus -> PlayerFocus.CONTROLS

                    // They lead to the other button.
                    intro?.hasMore == true && focus.isInPrompt && event.key.isSideways -> PlayerFocus.CONTROLS

                    else -> focus.current
                }
                keys.handle(event, target)
            }.onKeyEvent(focusManager::moveFocus)
            .focusTarget()
            .then(
                if (keepsAwake) Modifier.keepScreenOn() else Modifier,
            ).pointerInput(Unit) {
                fun sideOf(tap: Offset) = (tap.x * 3 / size.width).toInt() - 1
                detectTapGestures(
                    onDoubleTap = { currentOnTap(sideOf(it), true) },
                    onTap = { currentOnTap(sideOf(it), false) },
                )
            }.pointerInput(Unit) {
                var lastPosition: Offset? = null
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.first()
                        val isMouse = change.type == PointerType.Mouse
                        when (event.type) {
                            PointerEventType.Press -> {
                                usesKeys = false
                                pointerType = change.type
                                interactions++
                            }

                            PointerEventType.Release -> {
                                interactions++
                                // Otherwise the keys would act on the button that was clicked.
                                if (isMouse) pictureFocus.requestFocus()
                            }

                            PointerEventType.Exit -> {
                                if (isMouse) requestedControls = Controls.NONE
                            }

                            PointerEventType.Move -> {
                                // Touch moves are part of a tap, which toggles the controls.
                                if (isMouse && lastPosition != change.position) {
                                    usesKeys = false
                                    interactions++
                                    requestedControls = Controls.ALL
                                    lastPosition = change.position
                                }
                            }

                            else -> {}
                        }
                    }
                }
            },
    ) {
        Box(Modifier.shrinksTo(smallPicture, isSmall = isUpNext)) { picture() }

        var controlsHeight by remember { mutableStateOf(0.dp) }
        // It shows the controls on its way to the buttons on the picture, which must not move away from it.
        val hasMouse = composePlatform == ComposePlatform.DESKTOP && !isTelevision
        if (!isUpNext) {
            val inset = maxOf(if (controls == Controls.NONE) 0.dp else controlsHeight, prompt.height)
            PlayerSubtitles(playerHandle, inset, subtitleLook)
        }

        errorMessage?.takeUnless { isChoosingTracks || isInPictureInPicture }?.let { message ->
            val retryFocus = remember { FocusRequester() }
            PlayerPanel(message, Modifier.fadesIn().initialFocus(retryFocus, isWanted = usesKeys)) {
                Button(
                    onClick = playerHandle::retry,
                    modifier = Modifier.focusRequester(retryFocus).focusBorder(ButtonDefaults.shape),
                ) { Text("Try again", color = Color.White) }
                // Another audio track, a lower quality or the original sound can work.
                if (tracks.hasChoice || qualities.options.isNotEmpty() || isNightModeOn != null) {
                    OutlinedButton(onClick = { isChoosingTracks = true }, modifier = Modifier.focusBorder(ButtonDefaults.shape)) {
                        Text(PLAYBACK_OPTIONS, color = Color.White)
                    }
                }
                if (onReportProblem != null) {
                    OutlinedButton(onClick = onReportProblem, modifier = Modifier.focusBorder(ButtonDefaults.shape)) {
                        Text(REPORT_PROBLEM, color = Color.White)
                    }
                }
                OutlinedButton(onClick = onClose, modifier = Modifier.focusBorder(ButtonDefaults.shape)) {
                    Text(CLOSE_PLAYER, color = Color.White)
                }
            }
        }

        channel?.takeIf { isChannelAsking && !isChoosingTracks && !isInPictureInPicture }?.let { asking ->
            val continueFocus = remember { FocusRequester() }
            PlayerPanel(
                message = STILL_WATCHING,
                modifier = Modifier.fadesIn().initialFocus(continueFocus, isWanted = usesKeys),
                icon = Icons.Rounded.LiveTv,
            ) {
                Button(
                    onClick = asking::goLive,
                    modifier = Modifier.focusRequester(continueFocus).focusBorder(ButtonDefaults.shape),
                ) { Text("Continue", color = Color.White) }
                OutlinedButton(onClick = onClose, modifier = Modifier.focusBorder(ButtonDefaults.shape)) {
                    Text(CLOSE_PLAYER, color = Color.White)
                }
            }
        }

        if (isUpNext) {
            UpNextScreen(
                next = episodes.next,
                cards = upNext,
                secondsLeft = nextOffer.secondsLeft,
                startsNext = sleep?.time != SleepTime.END,
                isAsking = nextOffer.isAsking,
                isTelevision = isTelevision,
                takesFocus = usesKeysForUpNext,
                onPlacePicture = { picture ->
                    smallPicture = playerCoordinates?.takeIf { it.isAttached }?.localBoundingBoxOf(picture)
                },
                onKeepWatching = nextOffer::dismiss,
                onPlayNext = { episodes.next?.let { onPlayEpisode(it.mediaLinkId) } },
                onPlay = { card ->
                    val mediaLinkId = card.mediaLinkId
                    if (mediaLinkId == episodes.next?.mediaLinkId) {
                        mediaLinkId?.let(onPlayEpisode)
                    } else {
                        mediaLinkId?.let(onPlayOther)
                    }
                },
                onClose = onClose,
            )
        }

        PlayerCenter(
            playerHandle = playerHandle,
            episodes = episodes,
            hasButtons = hasCenteredButtons,
            areButtonsVisible = controls == Controls.ALL,
            isLoading = playerState == PlayerHandle.State.BUFFERING && !isInPictureInPicture && !isUpNext && !hasPanel,
            playFocus = playFocus,
            onSkip = { skip(it) },
            onPlayEpisode = onPlayEpisode,
            insets = insets,
        )

        if (controls != Controls.NONE) {
            tapSeek?.let {
                val side = if (it.isForward) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft
                SeekHint(it, Modifier.align(side), insets)
            }
        }

        val playback = channel?.playback
        if (channel != null && playback != null && !isInPictureInPicture) {
            if (playback.channel.watermark && controls != Controls.ALL) {
                ChannelLogo(playback.channel, Modifier.align(Alignment.TopEnd).windowInsetsPadding(insets).padding(24.dp))
            }
            ChannelOverlay(
                channel = channel,
                playback = playback,
                areButtonsVisible = controls == Controls.ALL,
                onClose = onClose,
                insets = insets,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
        PlayerTopBar(
            title = title,
            subtitle = subtitle,
            isVisible = controls == Controls.ALL,
            isTelevision = isTelevision,
            onShowDevices = onShowDevices,
            onShowCast = onShowCast,
            isCasting = isCasting,
            onClose = onClose,
            insets = insets,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        ViewingTimeNotice(
            hints = playerHandle.viewingTimeHints,
            isVisible = !isInPictureInPicture && errorMessage == null,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // Below the controls, so that the preview of the position is in front of its buttons.
        key(mediaLinkId, nextOffer) {
            PlayerPrompt(
                playerHandle = playerHandle,
                mediaLinkId = mediaLinkId,
                next = episodes.next,
                nextOffer = nextOffer,
                isUpNextShown = isUpNext,
                startsNext = sleep?.time != SleepTime.END,
                // No panel is shown there, and it must not keep the next episode from starting.
                isBlocked = hasPanel && !isInPictureInPicture,
                isInPictureInPicture = isInPictureInPicture,
                areControlsVisible = controls == Controls.ALL,
                controlsHeight = controlsHeight.takeIf { controls != Controls.NONE || hasMouse },
                isTelevision = isTelevision,
                usesKeys = usesKeys,
                skipMode = skipMode,
                focus = focus,
                state = prompt,
                onSkip = { position, isByUser ->
                    keySeek.take()
                    playerHandle.seekByUser(position)
                    // Shows for a moment where the video goes on.
                    if (isByUser && requestedControls == Controls.NONE) requestedControls = Controls.POSITION
                },
                onStartNext = { episodes.next?.let { onStartNext(it.mediaLinkId) } },
                onPlayNext = { episodes.next?.let { onPlayEpisode(it.mediaLinkId) } },
                modifier = Modifier.align(Alignment.BottomEnd),
                intro = intro,
                insets = insets,
            )
        }

        val density = LocalDensity.current
        PlayerBottomBar(
            playerHandle = playerHandle,
            episodes = episodes,
            isVisible = controls != Controls.NONE,
            areButtonsVisible = areButtonsVisible,
            hasCenteredButtons = hasCenteredButtons,
            isTelevision = isTelevision,
            scrubbed = scrubbed,
            focus = focus,
            prompt = prompt,
            playFocus = playFocus,
            onScrub = {
                keySeek.take()
                dragged = it
            },
            onSeek = {
                keySeek.take()
                playerHandle.seekToPercent(it)
            },
            onSkip = { skip(it) },
            onPlayEpisode = onPlayEpisode,
            onShowOptions = { isChoosingTracks = true },
            isFullscreen = isFullscreen,
            onToggleFullscreen = { isFullscreen = !isFullscreen }.takeIf { !isTelevision && composePlatform == ComposePlatform.DESKTOP },
            insets = insets,
            modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged {
                // Without the buttons it is lower for a moment, nothing has to move for that.
                if (controls == Controls.ALL && it.height > 0) controlsHeight = with(density) { it.height.toDp() }
            },
        )

        val markers by playerHandle.markersFlow.collectAsState()
        val chapters = remember(markers) { markers.filter { it.type == MediaMarkerType.CHAPTER } }
        // Read once when the options open, as nobody waits there for the next chapter.
        val currentChapter = remember(chapters, isChoosingTracks) {
            val position = playerHandle.progressFlow.value
            chapters.lastOrNull { position >= it.start }
        }
        if (isChoosingTracks && isFindingSubtitles && !isInPictureInPicture) {
            val closeFinder = { isFindingSubtitles = false }
            SubtitleFinderPanel(subtitleFinder(closeFinder), takesFocus = usesKeys, onClose = closeFinder)
        } else if (isChoosingTracks && isChoosingChapter && !isInPictureInPicture) {
            val previews by playerHandle.previewsFlow.collectAsState()
            ChaptersPanel(
                chapters = chapters,
                current = currentChapter,
                pictureAt = remember(previews) { previews?.let { it::sceneAt } },
                takesFocus = usesKeys,
                onSelect = { chapter ->
                    keySeek.take()
                    playerHandle.seekByUser(chapter.start)
                    isChoosingChapter = false
                    closeOptions()
                },
                onClose = { isChoosingChapter = false },
            )
        } else if (isChoosingTracks && !isInPictureInPicture) {
            TracksPanel(
                tracks = tracks,
                qualities = qualities,
                isNightModeOn = isNightModeOn,
                audioDelay = audioDelay,
                speed = speed,
                sleep = sleep,
                takesFocus = usesKeys,
                onSelectAudio = playerHandle::selectAudioTrack,
                onSelectSubtitles = playerHandle::selectSubtitleTrack,
                onSelectQuality = playerHandle::selectQuality,
                onSelectAutomaticQuality = playerHandle::selectAutomaticQuality,
                onNightModeChange = playerHandle::setNightMode,
                onSubtitleDelayChange = playerHandle::delaySubtitles,
                onAudioDelayChange = playerHandle::delayAudio,
                onSelectSpeed = playerHandle::setSpeed,
                onSelectSleep = sleepTimer::choose,
                onClose = { closeOptions() },
                onFindSubtitles = { isFindingSubtitles = true },
                currentChapter = currentChapter?.name(chapters),
                onShowChapters = { isChoosingChapter = true }.takeIf { chapters.isNotEmpty() },
                onReportProblem = onReportProblem?.let { report ->
                    {
                        closeOptions()
                        report()
                    }
                },
            )
        }
    }
}

/** On its own, because it changes with every line. */
@Composable
private fun PlayerSubtitles(
    playerHandle: PlayerHandle,
    bottomInset: Dp,
    look: SubtitleLook,
) {
    val cues by playerHandle.cuesFlow.collectAsState()
    Subtitles(cues = cues, bottomInset = bottomInset, look = look)
}

private val PlayerHandle.State.isActive: Boolean
    get() = this == PlayerHandle.State.BUFFERING || this == PlayerHandle.State.READY

/** @param isWaiting for the next program of a channel. Without a screen the system would pause it. */
internal fun keepsScreenOn(
    playWhenReady: Boolean,
    isInterrupted: Boolean,
    state: PlayerHandle.State,
    isCasting: Boolean,
    isWaiting: Boolean = false,
): Boolean = playWhenReady && !isInterrupted && (state.isActive || isWaiting) && !isCasting

private fun AnyStreamClient.loadPlayedMedia(
    mediaLinkId: MediaLinkId,
    playlistId: UserListId?,
    downloads: Downloads?,
): Flow<PlayedMedia> =
    flow {
        val downloaded = downloads?.items?.value.orEmpty()
        val offlineItem = downloaded
            .find { it.mediaLinkId == mediaLinkId }
            ?.record
            ?.title
            ?.toMediaItem()
        if (offlineItem != null) {
            // Without a connection it can take a while until the request fails.
            val episodes = if (playlistId == null) downloaded.findAdjacentEpisodes(mediaLinkId) else AdjacentEpisodes()
            emit(PlayedMedia(offlineItem, episodes))
        }
        val response = fetchOrNull { library.findMediaLink(mediaLinkId) }
        if (response?.metadata == null && offlineItem != null) return@flow
        val media = PlayedMedia(response?.toPlayedItem(), isBonusFile = response?.bonusFile != null)
        emit(media)
        val episodes = if (playlistId == null) {
            // Needs more requests with older servers.
            library.findAdjacentEpisodes(response?.metadata)
        } else {
            playlists.findAdjacentTitles(playlistId, mediaLinkId, media.item?.mediaId)
        }
        emit(media.copy(episodes = episodes))
    }

/** Playback works without these details. */
private suspend fun <T> fetchOrNull(fetch: suspend () -> T): T? {
    return try {
        fetch()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}

@Composable
private fun PlayerPanel(
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.ErrorOutline,
    buttons: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .padding(Space.m)
            .widthIn(max = 520.dp)
            .background(Color.Black.copy(alpha = 0.85f), Corners.large)
            .verticalScroll(rememberScrollState())
            .padding(Space.l),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        Icon(icon, contentDescription = null, tint = SECONDARY_TEXT, modifier = Modifier.size(40.dp))
        Text(
            text = message,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterHorizontally)) { buttons() }
    }
}
