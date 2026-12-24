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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.StartOver
import anystream.client.api.PlaybackSessionException
import anystream.client.api.PlaybackSessionHandle
import anystream.components.activity.BiIcon
import anystream.libs.VideoJs
import anystream.libs.VjsOptions
import anystream.libs.VjsPlayer
import anystream.libs.toVjsSource
import anystream.models.AudioMode
import anystream.models.MediaLinkId
import anystream.models.PlaybackSource
import anystream.models.api.CinemaVideo
import anystream.presentation.player.subtitle
import anystream.presentation.player.title
import anystream.util.PlayerShortcut
import anystream.util.adaptiveStreamOptions
import anystream.util.findStreamBandwidth
import anystream.util.measureBandwidth
import anystream.util.rememberBandwidth
import anystream.util.videoJsCapabilities
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Video
import org.w3c.dom.HTMLElement
import kotlin.time.Duration.Companion.seconds

private const val CONTROL_HIDE_DELAY = 2_750L

/** The videos that are still to be played before a movie. */
@Stable
internal class CinemaState {
    /** Null until the server has told. */
    private var videos by mutableStateOf<List<CinemaVideo>?>(null)

    val current: CinemaVideo? get() = videos?.firstOrNull()
    val isOver: Boolean get() = videos?.isEmpty() == true
    val hasMore: Boolean get() = videos.orEmpty().size > 1

    /** Does nothing when the user didn't want to wait for them. */
    fun show(videos: List<CinemaVideo>) {
        if (this.videos == null) this.videos = videos
    }

    /** Can be called more than once for a [video]. */
    fun skip(video: CinemaVideo) {
        if (video == current) videos = videos?.drop(1)
    }

    fun skipAll() {
        videos = emptyList()
    }
}

/** @param isBlocked when the video starts at once, for example because others are watching it too. */
@Composable
internal fun rememberCinema(
    mediaLinkId: MediaLinkId,
    startOver: StartOver?,
    isBlocked: Boolean,
): CinemaState {
    val client = LocalAnyStreamClient.current
    val cinema = remember(mediaLinkId, startOver) { CinemaState().also { if (isBlocked) it.skipAll() } }
    LaunchedEffect(cinema, isBlocked) {
        if (isBlocked) cinema.skipAll() else cinema.show(client.cinema.findVideos(mediaLinkId, startsOver = startOver != null))
    }
    return cinema
}

/** Of the current video. */
@Stable
private class CinemaPlayback {
    var player by mutableStateOf<VjsPlayer?>(null)
    var isPlaying by mutableStateOf(false)
    var isLoading by mutableStateOf(true)

    fun toggle() {
        val player = player ?: return
        if (player.paused()) player.play() else player.pause()
    }
}

/** Plays what [cinema] has in the large player until it is over. What can't be played is left out. */
@Composable
internal fun CinemaPlayer(
    cinema: CinemaState,
    isAsleep: MutableState<Boolean>,
    container: HTMLElement?,
    isFullscreen: Boolean,
    setFullscreen: ((Boolean) -> Unit)?,
    onClose: () -> Unit,
) {
    val video = cinema.current
    val playback = remember(video) { CinemaPlayback() }
    val activityFlow = remember { MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST) }
    val isActive by remember {
        activityFlow.transformLatest {
            emit(true)
            delay(CONTROL_HIDE_DELAY)
            emit(false)
        }
    }.collectAsState(true)
    val toggleFullscreen = { setFullscreen?.invoke(!isFullscreen) }
    PlayerInput(
        container = container,
        isInMiniMode = false,
        isMenuOpen = false,
        onActivity = { activityFlow.tryEmit(Unit) },
        onShortcut = { shortcut ->
            when (shortcut) {
                PlayerShortcut.TogglePlayback -> playback.toggle()
                PlayerShortcut.ToggleFullscreen -> toggleFullscreen()
                PlayerShortcut.ToggleSound -> playback.player?.also { it.muted(!it.muted()) }
                PlayerShortcut.NextEpisode -> video?.let(cinema::skip)
                is PlayerShortcut.ChangeVolume -> playback.player?.changeVolume(shortcut.steps)
                else -> Unit
            }
        },
    )
    if (video != null) {
        key(video.mediaLinkId) {
            CinemaPicture(
                video = video,
                playback = playback,
                isAsleep = isAsleep,
                onActivity = { activityFlow.tryEmit(Unit) },
                onToggleFullscreen = { toggleFullscreen() },
                onOver = { cinema.skip(video) },
            )
        }
    }
    Div({
        classes("as-player-top-bar")
        if (!isActive && playback.isPlaying) classes("is-hidden")
    }) {
        Div({ classes("as-player-info") }) {
            Div({ classes("as-player-title") }) { Text(video?.title.orEmpty()) }
            video?.subtitle?.let { Div({ classes("as-player-subtitle") }) { Text(it) } }
        }
        PlayerButton(CLOSE_PLAYER, "bi-x-lg", onClick = onClose)
    }
    if (playback.isLoading) {
        Div({
            classes("as-player-loading")
            attr("role", "status")
            attr("aria-label", "Loading")
        }) { Div({ classes("spinner-border") }) }
    } else if (!playback.isPlaying) {
        Div({
            classes("as-player-play")
            attr("aria-hidden", "true")
            onClick { playback.toggle() }
        }) { BiIcon("bi-play-fill") }
    }
    if (video != null) {
        Div({ classes("as-player-skip", "is-cinema") }) {
            CinemaButton("Skip") { cinema.skip(video) }
            if (cinema.hasMore) CinemaButton("Skip all", onClick = cinema::skipAll)
        }
    }
}

@Composable
private fun CinemaButton(
    label: String,
    onClick: () -> Unit,
) {
    Button({
        classes("as-player-pill")
        attr("type", "button")
        // Otherwise space would press it again instead of pausing the next video.
        onMouseDown { it.preventDefault() }
        onClick { onClick() }
    }) { Text(label) }
}

@Composable
private fun CinemaPicture(
    video: CinemaVideo,
    playback: CinemaPlayback,
    isAsleep: MutableState<Boolean>,
    onActivity: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onOver: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val currentOnToggleFullscreen by rememberUpdatedState(onToggleFullscreen)
    var session by remember { mutableStateOf<PlaybackSessionHandle?>(null) }
    var source by remember { mutableStateOf<PlaybackSource?>(null) }
    LaunchedEffect(Unit) {
        val newSession = client.stream.playbackSession(
            scope = this,
            mediaLinkId = video.mediaLinkId,
            capabilities = ::videoJsCapabilities,
            quality = client.playbackPreferences.maxQuality,
            audioMode = AudioMode.NIGHT.takeIf { client.playbackPreferences.isNightModeOn },
            adaptsQuality = client.playbackPreferences.isQualityAutomatic,
            bandwidth = findStreamBandwidth(),
        )
        session = newSession
        launch {
            newSession.failure.filterNotNull().first()
            onOver()
        }
        try {
            source = newSession.source.await()
        } catch (_: PlaybackSessionException) {
            // Reported by the failure flow
        }
    }
    LaunchedEffect(isAsleep.value) { if (isAsleep.value) playback.player?.pause() }
    Div({ classes("as-player-video") }) {
        Video({
            classes("video-js", "h-100", "w-100")
            // iPhones would open their own player.
            attr("playsinline", "")
            onClick { playback.toggle() }
            onTouchEnd { event ->
                // video.js does the same in most browsers, so there is no click to rely on.
                event.preventDefault()
                onActivity()
                playback.toggle()
            }
            onDoubleClick { currentOnToggleFullscreen() }
            ref { element ->
                val player = VideoJs.default(
                    element,
                    VjsOptions {
                        errorDisplay = false
                        controlBar = false
                        loadingSpinner = false
                        html5 = adaptiveStreamOptions()
                    },
                )
                playback.player = player
                player.measureBandwidth()
                player.restoreVolume()
                player.on("error") { onOver() }
                element.ontimeupdate = {
                    session?.updatePosition(element.currentTime.seconds)
                    true
                }
                element.onplay = {
                    isAsleep.value = false
                    playback.isPlaying = true
                    session?.updatePaused(false)
                    true
                }
                element.onpause = {
                    playback.isPlaying = false
                    if (!element.ended) session?.updatePaused(true)
                    true
                }
                element.onwaiting = {
                    playback.isLoading = true
                    true
                }
                element.oncanplay = {
                    playback.isLoading = false
                    true
                }
                element.onended = {
                    onOver()
                    true
                }
                onDispose {
                    playback.player = null
                    element.ontimeupdate = null
                    element.onplay = null
                    element.onpause = null
                    element.onwaiting = null
                    element.oncanplay = null
                    element.onended = null
                    player.rememberBandwidth()
                    player.dispose()
                    session?.close()
                }
            }
        }) {
            LaunchedEffect(source) {
                source?.let {
                    playback.player?.src(it.toVjsSource())
                    if (!isAsleep.value) playback.player?.play()
                }
            }
        }
    }
}
