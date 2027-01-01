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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import anystream.LocalAnyStreamClient
import anystream.client.PlayerTracks
import anystream.client.api.PlaybackSessionException
import anystream.client.api.PlaybackSessionHandle
import anystream.client.cast.CAST_LABEL
import anystream.client.cast.CAST_UNREACHABLE
import anystream.client.cast.CastSubtitle
import anystream.client.cast.canCastFrom
import anystream.client.cast.castCapabilities
import anystream.client.cast.castMimeType
import anystream.client.cast.castSubtitles
import anystream.components.activity.BiIcon
import anystream.models.AudioMode
import anystream.models.MediaItem
import anystream.models.MediaLinkId
import anystream.models.UserListId
import anystream.models.api.TvPlayback
import anystream.models.api.toPlayedItem
import anystream.playerMediaLinkId
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.ButtonReveal
import anystream.presentation.player.PlayNext
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.presentation.player.StillWatching
import anystream.presentation.player.UpNextOffer
import anystream.presentation.player.findAdjacentEpisodes
import anystream.presentation.player.findAdjacentTitles
import anystream.util.CastMedia
import anystream.util.CastPlayback
import anystream.util.CastRequest
import anystream.util.GoogleCast
import anystream.util.PlayerSeeker
import anystream.util.SEEK_STEP
import anystream.util.activeTrackIds
import anystream.util.formatted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val CAST_FAILED = "Couldn't play this video on your TV"

private val STATUS_INTERVAL = 500.milliseconds

/** For the title, playback doesn't need it. */
private val TITLE_TIMEOUT = 2.seconds

/** Is only there when the user has turned it on and Chrome has found a TV. */
@Composable
internal fun CastButton() {
    if (!GoogleCast.canCast) return
    PlayerButton(CAST_LABEL, "bi-cast") { GoogleCast.showDevices() }
}

/**
 * Controls the TV that is connected. The browser still has the session with the server and reports the position.
 *
 * @param live what is on when a channel is played.
 * @param onRestart starts another session, in the browser when the TV is disconnected.
 */
@Composable
internal fun CastPlayer(
    mediaLinkId: MediaLinkId,
    live: TvPlayback?,
    onTune: (TvPlayback, isAutomatic: Boolean) -> Unit,
    playlistId: UserListId?,
    resumePosition: Duration?,
    replaces: String?,
    isInMiniMode: Boolean,
    onMiniModeChange: (Boolean) -> Unit,
    tracks: PlayerTracks,
    playWhenReady: Boolean,
    sleepTimer: SleepTimer,
    isAsleep: MutableState<Boolean>,
    stillWatching: StillWatching,
    upNextOffer: UpNextOffer,
    onPlayEpisode: (PlayNext) -> Unit,
    onRestart: (position: Duration?, token: String?, isPlaying: Boolean) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val channel = rememberChannelPlayback(live, resumePosition, onTune)
    var sessionHandle by remember { mutableStateOf<PlaybackSessionHandle?>(null) }
    var media by remember { mutableStateOf<CastMedia?>(null) }
    var playback by remember { mutableStateOf(CastPlayback.LOADING) }
    var isPlaying by remember { mutableStateOf(playWhenReady) }
    var position by remember { mutableStateOf(resumePosition) }
    var duration by remember { mutableStateOf(ZERO) }
    var subtitles by remember { mutableStateOf(emptyList<CastSubtitle>()) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val deviceName = remember { GoogleCast.deviceName ?: "your TV" }
    val trackState by tracks.state.collectAsState()
    var episodes by remember { mutableStateOf(AdjacentEpisodes()) }
    var areEpisodesKnown by remember { mutableStateOf(false) }
    val loadedItem = remember { CompletableDeferred<MediaItem?>() }
    val mediaItem by produceState<MediaItem?>(null) {
        val response = try {
            client.library.findMediaLink(mediaLinkId)
        } catch (_: Throwable) {
            null
        }
        val item = response?.toPlayedItem()
        value = item
        loadedItem.complete(item)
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

    fun fail(message: String) {
        if (errorMessage != null) return
        errorMessage = message
        media?.stop()
        sessionHandle?.close()
        tracks.fail()
    }

    suspend fun load(start: Duration): CastMedia? {
        val source = sessionHandle?.source?.await() ?: return null
        val item = withTimeoutOrNull(TITLE_TIMEOUT) { loadedItem.await() }
        val request = CastRequest(
            url = source.url,
            mimeType = source.castMimeType,
            title = item?.contentTitle.orEmpty(),
            subtitle = item?.run { listOfNotNull(subtitle1, subtitle2) }?.joinToString(" · ")?.ifEmpty { null },
            artworkUrl = item?.let { client.images.buildImageUrl("poster", it.rootMetadataId ?: it.mediaId, 600) },
            subtitles = subtitles,
        )
        return try {
            GoogleCast.load(request, start, isPlaying, tracks.state.value.subtitleTrack)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            println("[cast] failed to load: $e")
            // Otherwise the browser continues.
            if (GoogleCast.isConnected) fail(CAST_FAILED)
            null
        }
    }

    LaunchedEffect(Unit) {
        val session = client.stream.playbackSession(
            scope = this,
            mediaLinkId = mediaLinkId,
            // Chrome doesn't tell the model.
            capabilities = { castCapabilities(modelName = null) },
            replaces = replaces,
            tracks = tracks.choice,
            quality = client.playbackPreferences.maxQuality,
            audioMode = AudioMode.NIGHT.takeIf { client.playbackPreferences.isNightModeOn },
            streamsSubtitles = true,
            adaptsQuality = client.playbackPreferences.isQualityAutomatic,
            startPosition = resumePosition,
            channelId = live?.channel?.id,
            airingStart = live?.airing?.start,
        )
        sessionHandle = session
        launch {
            fail(
                session.failure
                    .filterNotNull()
                    .first()
                    .message,
            )
        }
        val source = try {
            val state = session.initialPlaybackState.await()
            duration = state.runtime
            if (position == null) position = state.position
            session.source.await()
        } catch (_: PlaybackSessionException) {
            // Reported by the failure flow
            return@LaunchedEffect
        }
        if (!canCastFrom(source.url)) return@LaunchedEffect fail(CAST_UNREACHABLE)
        subtitles = source.castSubtitles
        tracks.begin(mediaLinkId, session.token, source) { position ?: ZERO }
        media = load(position ?: ZERO)
    }
    LaunchedEffect(media) {
        val current = media ?: return@LaunchedEffect
        while (errorMessage == null && GoogleCast.isConnected) {
            playback = current.playback
            when (playback) {
                CastPlayback.PLAYING, CastPlayback.PAUSED -> {
                    val isPaused = playback == CastPlayback.PAUSED
                    isPlaying = !isPaused
                    if (isPaused) channel?.onPaused()
                    position = current.position
                    sessionHandle?.updatePosition(current.position)
                    sessionHandle?.updatePaused(isPaused)
                }

                CastPlayback.ENDED -> {
                    position = duration
                    sessionHandle?.updatePosition(duration)
                }

                CastPlayback.FAILED -> {
                    fail(CAST_FAILED)
                }

                CastPlayback.LOADING, CastPlayback.STOPPED -> {}
            }
            delay(STATUS_INTERVAL)
        }
    }
    val currentOnRestart by rememberUpdatedState(onRestart)
    val restart = { shouldPlay: Boolean ->
        sessionHandle?.close()
        currentOnRestart(position, sessionHandle?.token, shouldPlay)
    }
    LaunchedEffect(Unit) {
        snapshotFlow { GoogleCast.isConnected }.first { !it }
        restart(isPlaying)
    }
    DisposableEffect(Unit) {
        onDispose {
            tracks.end()
            if (GoogleCast.isConnected) media?.stop()
        }
    }
    LaunchedEffect(media, trackState.subtitleTrack) { media?.showSubtitles(subtitles.activeTrackIds(trackState.subtitleTrack)) }
    LaunchedEffect(isAsleep.value) {
        if (!isAsleep.value) return@LaunchedEffect
        isPlaying = false
        media?.pause()
        channel?.onAsleep()
    }

    val hasEnded = playback == CastPlayback.ENDED
    val sleep by sleepTimer.state.collectAsState()
    LaunchedEffect(hasEnded) {
        upNextOffer.update(position ?: ZERO, duration, hasEnded)
        if (!hasEnded) return@LaunchedEffect
        sleepTimer.onEnded()
        if (channel != null) {
            channel.onEnded(stillWatching.isUnsure, isAsleep.value)
        } else if (stillWatching.isUnsure) {
            upNextOffer.ask()
        }
    }
    LaunchedEffect(errorMessage) {
        if (errorMessage != null) channel?.onFailed(stillWatching.isUnsure, isAsleep.value)
    }
    CloseAtEndEffect(
        offer = upNextOffer,
        hasEnded = { channel == null && playback == CastPlayback.ENDED && errorMessage == null },
        isNextKnown = { areEpisodesKnown },
        hasNext = { episodes.next != null },
    )
    episodes.next?.takeIf { hasEnded && errorMessage == null }?.let { next ->
        CountDownEffect(
            offer = upNextOffer,
            canCountDown = !isAsleep.value && sleep?.time != SleepTime.END,
            onPlay = {
                stillWatching.onAutomaticStart()
                onPlayEpisode(next)
            },
        )
        NextEpisodePrompt(upNextOffer, next) { onPlayEpisode(next) }
    }

    fun seekTo(target: Duration) {
        channel?.onSeek(target)
        position = target
        if (playback == CastPlayback.ENDED) {
            // The TV forgets what has ended.
            media = null
            playback = CastPlayback.LOADING
            isPlaying = true
            scope.launch { media = load(target) }
        } else {
            media?.seekTo(target)
        }
    }
    val seeker = remember {
        PlayerSeeker(
            scope = scope,
            position = { position ?: ZERO },
            duration = { if (media == null || errorMessage != null) ZERO else duration },
            onSeek = { seekTo(it) },
        )
    }

    if (!isInMiniMode) {
        PlayerTopBar(
            isVisible = true,
            isFullscreen = false,
            mediaItem = mediaItem,
            onEnterMiniMode = { onMiniModeChange(true) },
            onShowDevices = null,
            onClose = { playerMediaLinkId.value = null },
        )
    }
    val keepWatching = {
        isAsleep.value = false
        channel?.goLive()
        Unit
    }
    if (channel != null && live != null) {
        Div({
            classes("as-player-hint")
            attr("role", "status")
        }) { channel.notice?.let { Div { Text(it) } } }
        PlayerPills(
            pills = channel.pills(
                onKeepWatching = keepWatching,
                onStartOver = {
                    if (media == null || errorMessage != null) onTune(live.fromStart(client.liveTv.now()), false) else seekTo(ZERO)
                },
            ),
            reveal = remember { ButtonReveal() },
            areControlsVisible = !isInMiniMode,
            isRaised = !isInMiniMode,
            isPlaying = isPlaying,
            isInMiniMode = isInMiniMode,
        )
    }
    val message = errorMessage
    if (message != null) {
        PlayerErrorPanel(
            message = message,
            isInMiniMode = isInMiniMode,
            onOpenSettings = null,
            onReportProblem = null,
            onRetry = { restart(true) },
            onClose = { playerMediaLinkId.value = null },
        )
        return
    }
    Div({
        classes("as-player-cast")
        attr("role", "status")
    }) {
        BiIcon("bi-cast")
        Text(if (media == null) "Starting on $deviceName" else "Playing on $deviceName")
    }
    Div({ classes("as-player-controls") }) {
        if (!isInMiniMode) {
            Div({ classes("as-player-timeline") }) {
                Span({ classes("as-player-time") }) { Text((seeker.target ?: position ?: ZERO).formatted()) }
                SeekBar(position ?: ZERO, duration, buffered = 0.0, chapters = emptyList(), previews = null, seeker = seeker)
                Span({ classes("as-player-time") }) { Text(if (duration.isPositive()) duration.formatted() else "") }
            }
        }
        Div({ classes("as-player-buttons") }) {
            EpisodeSkipButton(episodes.previous, isNext = false, onPlayEpisode)
            PlayerButton("Back ${SEEK_STEP.inWholeSeconds} seconds", "bi-arrow-counterclockwise") { seeker.seekBy(-SEEK_STEP) }
            val isRunning = isPlaying && !hasEnded
            PlayerButton(if (isRunning) "Pause" else "Play", if (isRunning) "bi-pause-fill" else "bi-play-fill") {
                stillWatching.onInput()
                isAsleep.value = false
                if (channel?.isAsking == true) {
                    keepWatching()
                } else if (hasEnded) {
                    seekTo(ZERO)
                } else {
                    isPlaying = !isRunning
                    if (isRunning) media?.pause() else media?.play()
                }
            }
            PlayerButton("Forward ${SEEK_STEP.inWholeSeconds} seconds", "bi-arrow-clockwise") { seeker.seekBy(SEEK_STEP) }
            EpisodeSkipButton(episodes.next, isNext = true, onPlayEpisode)
        }
        Div({ classes("as-player-extras") }) {
            if (isInMiniMode) {
                PlayerButton("Large player", "bi-chevron-up") { onMiniModeChange(false) }
                PlayerButton(CLOSE_PLAYER, "bi-x-lg") { playerMediaLinkId.value = null }
            } else {
                CastTracks(
                    tracks = trackState,
                    onSelectAudio = { if (tracks.chooseAudio(it)) restart(isPlaying) },
                    onSelectSubtitles = { if (tracks.chooseSubtitles(it)) restart(isPlaying) },
                )
            }
        }
    }
}

@Composable
private fun CastTracks(
    tracks: PlayerTracks.State,
    onSelectAudio: (index: Int) -> Unit,
    onSelectSubtitles: (id: String?) -> Unit,
) {
    if (tracks.audio.size > 1) {
        TrackSelect("Audio", tracks.audio.map { it.index.toString() to it.label }, tracks.audioTrack?.toString()) { index ->
            index?.toIntOrNull()?.let(onSelectAudio)
        }
    }
    val subtitles = tracks.subtitles.filter(tracks::canShow)
    if (subtitles.isNotEmpty()) {
        TrackSelect("Subtitles", listOf("" to "Subtitles off") + subtitles.map { it.id to it.label }, tracks.subtitleTrack.orEmpty()) {
            onSelectSubtitles(it?.ifEmpty { null })
        }
    }
}

@Composable
private fun TrackSelect(
    label: String,
    options: List<Pair<String, String>>,
    selected: String?,
    onSelect: (String?) -> Unit,
) {
    Select({
        classes("form-select", "w-auto")
        attr("aria-label", label)
        onChange { onSelect(it.value) }
    }) {
        options.forEach { (value, name) -> Option(value) { Text(name) } }
        DisposableEffect(selected, options) {
            scopeElement.value = selected.orEmpty()
            onDispose { }
        }
    }
}
