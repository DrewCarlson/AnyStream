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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import anystream.client.AnyStreamClient
import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.toMediaItem
import anystream.presentation.media.toPlayModel
import anystream.presentation.player.VideoPlayerModel
import anystream.ui.LocalAppGraph
import anystream.ui.generated.resources.*
import anystream.ui.util.EnableFullscreen
import anystream.ui.util.PLAYER_CONTROLS_VISIBILITY
import anystream.ui.util.noRippleClickable
import anystream.util.formatted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.painterResource
import kotlin.time.Duration

/** Subtitles are kept above the controls. */
private val CONTROLS_HEIGHT = 130.dp

@Composable
internal fun VideoPlayer(
    model: VideoPlayerModel,
    modifier: Modifier = Modifier,
) {
    val appGraph = LocalAppGraph.current
    // Scoped to this screen so leaving it disposes the player, but config changes do not.
    val viewModelStoreOwner = rememberViewModelStoreOwner()
    val playerViewModel = viewModel(viewModelStoreOwner) { PlayerViewModel(playerHandle = appGraph.playerHandle()) }
    val playerHandle = playerViewModel.playerHandle
    var shouldShowControls by remember { mutableStateOf(true) }
    var isChoosingTracks by remember { mutableStateOf(false) }
    val tracks by playerHandle.tracksFlow.collectAsState()
    val cues by playerHandle.cuesFlow.collectAsState()
    val isPlaying by playerHandle.playWhenReadyFlow.collectAsState()
    val playerState by playerHandle.stateFlow.collectAsState()
    val errorMessage by playerHandle.errorMessageFlow.collectAsState()
    val hasEnded = playerState == PlayerHandle.State.ENDED
    val metadata by produceState<MediaLookupResponse?>(null, model.mediaLinkId) {
        value = null
        value = fetchMetadata(appGraph.client, model.mediaLinkId)
    }
    val title = remember(metadata) { metadata?.playerTitle() }
    val nextEpisode by produceState<NextEpisode?>(null, metadata) {
        value = null
        value = (metadata as? EpisodeResponse)?.nextEpisode?.let { fetchNextEpisode(appGraph.client, it) }
    }

    EnableFullscreen(isUserRequested = false)

    LaunchedEffect(hasEnded) {
        if (hasEnded) shouldShowControls = true
    }

    LaunchedEffect(shouldShowControls, isPlaying, hasEnded) {
        if (shouldShowControls && isPlaying && !hasEnded) {
            delay(PLAYER_CONTROLS_VISIBILITY)
            shouldShowControls = false
        }
    }

    LaunchedEffect(model.mediaLinkId) {
        playerHandle.loadMediaLink(model.mediaLinkId)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .then(
                if (isPlaying && playerState.isActive) Modifier.keepScreenOn() else Modifier,
            ).pointerInput(Unit) {
                detectTapGestures { shouldShowControls = !shouldShowControls }
            }.pointerInput(Unit) {
                var lastPosition: Offset? = null
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        // Touch moves are part of a tap, which toggles the controls.
                        if (event.changes.first().type != PointerType.Mouse) continue
                        when (event.type) {
                            PointerEventType.Exit -> {
                                shouldShowControls = false
                            }

                            PointerEventType.Move -> {
                                val change = event.changes.first()
                                if (lastPosition != change.position) {
                                    shouldShowControls = true
                                    lastPosition = change.position
                                }
                            }

                            else -> {
                                Unit
                            }
                        }
                    }
                }
            },
    ) {
        PlatformVideoPlayer(
            playerHandle = playerHandle,
            modifier = Modifier
                .fillMaxSize(),
        )

        Subtitles(cues = cues, bottomInset = if (shouldShowControls) CONTROLS_HEIGHT else 0.dp)

        if (playerState == PlayerHandle.State.BUFFERING) {
            CircularProgressIndicator(color = Color.White)
        }

        errorMessage?.let { message ->
            PlayerPanel(message) {
                Button(onClick = playerHandle::retry) { Text("Retry", color = Color.White) }
                // Another audio track can work.
                if (tracks.hasChoice) {
                    OutlinedButton(onClick = { isChoosingTracks = true }) { Text("Audio and subtitles", color = Color.White) }
                }
                OutlinedButton(onClick = model.onClose) { Text("Close", color = Color.White) }
            }
        }

        nextEpisode?.takeIf { hasEnded }?.let { next ->
            PlayerPanel(message = "Next: ${next.title}") {
                Button(onClick = { model.onPlayNext(next.mediaLinkId) }) { Text("Play next episode", color = Color.White) }
            }
        }

        // Top bar controls
        AnimatedVisibility(
            visible = shouldShowControls && errorMessage == null,
            modifier = Modifier
                .align(Alignment.TopCenter),
            enter = slideInVertically { -it },
            exit = slideOutVertically { -it },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF181A20).copy(alpha = 0.6f))
                    .padding(WindowInsets.statusBars.asPaddingValues())
                    .padding(26.dp),
                horizontalArrangement = Arrangement.spacedBy(26.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    Icons.Rounded.ArrowDropDown,
                    colorFilter = ColorFilter.tint(Color.White),
                    contentDescription = "Pause and minimize player",
                    modifier = Modifier
                        .size(38.dp)
                        .noRippleClickable(onClick = model.onClose),
                )

                Text(
                    text = title.orEmpty(),
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                if (tracks.hasChoice) {
                    Image(
                        painter = painterResource(Res.drawable.ic_subtitle),
                        colorFilter = ColorFilter.tint(Color.White),
                        contentDescription = "Audio and subtitles",
                        modifier = Modifier
                            .size(32.dp)
                            .noRippleClickable { isChoosingTracks = true },
                    )
                }

                Image(
                    Icons.Rounded.Close,
                    colorFilter = ColorFilter.tint(Color.White),
                    contentDescription = "Stop playback and close player",
                    modifier = Modifier
                        .size(38.dp)
                        .rotate(180f)
                        .noRippleClickable(onClick = model.onClose),
                )
            }
        }

        // Bottom bar controls
        AnimatedVisibility(
            visible = shouldShowControls && errorMessage == null,
            modifier = Modifier
                .padding(WindowInsets.navigationBars.asPaddingValues())
                .align(Alignment.BottomCenter),
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            val enabledAlpha = 0.8f
            val disabledAlpha = 0.5f
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF181A20).copy(alpha = 0.6f))
                    .padding(bottom = 20.dp),
            ) {
                var overrideProgressPercent by remember { mutableStateOf<Float?>(null) }
                // Progress bar
                BoxWithConstraints(
                    modifier = Modifier
                        .height(14.dp)
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                ) {
                    Spacer(
                        Modifier
                            .fillMaxSize()
                            .background(Color.White),
                    )

                    val progressPercent by playerHandle.progressPercentFlow.collectAsState()
                    val bufferProgressPercent by playerHandle.bufferProgressPercentFlow.collectAsState()
                    Spacer(
                        Modifier
                            .fillMaxHeight()
                            .width(maxWidth * (overrideProgressPercent ?: bufferProgressPercent))
                            .background(Color.Red.copy(alpha = 0.5f)),
                    )
                    Spacer(
                        Modifier
                            .fillMaxHeight()
                            .width(maxWidth * (overrideProgressPercent ?: progressPercent))
                            .background(Color.Red),
                    )
                    Spacer(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        when (event.type) {
                                            PointerEventType.Press -> {
                                                val change = event.changes.first()
                                                overrideProgressPercent = change.position.x / constraints.maxWidth
                                                change.consume()
                                            }

                                            PointerEventType.Release -> {
                                                val change = event.changes.first()
                                                playerHandle.seekToPercent(change.position.x / constraints.maxWidth)
                                                overrideProgressPercent = null
                                                change.consume()
                                            }

                                            PointerEventType.Move -> {
                                                val change = event.changes.first()
                                                if (event.buttons.isPrimaryPressed || change.type == PointerType.Touch) {
                                                    overrideProgressPercent = change.position.x / constraints.maxWidth
                                                    change.consume()
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                    )
                }

                // Progress labels
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    val currentProgress by playerHandle.progressFlow.collectAsState()
                    val currentDuration by playerHandle.durationFlow.collectAsState()

                    Text(
                        text = currentProgress.formatted(),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                    )

                    Spacer(Modifier.weight(1f))

                    Text(
                        text = currentDuration.formatted(),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 30.dp),
                    horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val canSkipForward by playerHandle.canSkipForward.collectAsState()
                    val canSkipBackward by playerHandle.canSkipBackward.collectAsState()

                    // Backward button
                    Image(
                        painter = painterResource(Res.drawable.ic_backward),
                        colorFilter = ColorFilter.tint(Color.White),
                        contentDescription = null,
                        modifier = Modifier
                            .alpha(if (canSkipBackward) enabledAlpha else disabledAlpha)
                            .size(24.dp)
                            .noRippleClickable { playerHandle.skipBackward() },
                    )

                    // Play/Pause button
                    Image(
                        painter = painterResource(
                            if (isPlaying && !hasEnded) {
                                Res.drawable.ic_pause
                            } else {
                                Res.drawable.ic_play
                            },
                        ),
                        colorFilter = ColorFilter.tint(Color.White),
                        contentDescription = null,
                        modifier = Modifier
                            .alpha(enabledAlpha)
                            .size(42.dp)
                            .noRippleClickable {
                                if (hasEnded) {
                                    playerHandle.seekTo(Duration.ZERO)
                                    playerHandle.play()
                                } else {
                                    playerHandle.togglePlaying()
                                }
                            },
                    )

                    // Forward button
                    Image(
                        painter = painterResource(Res.drawable.ic_forward),
                        colorFilter = ColorFilter.tint(Color.White),
                        contentDescription = null,
                        modifier = Modifier
                            .alpha(if (canSkipForward) enabledAlpha else disabledAlpha)
                            .size(24.dp)
                            .noRippleClickable { playerHandle.skipForward() },
                    )
                }
            }
        }

        if (isChoosingTracks) {
            TracksPanel(
                tracks = tracks,
                onSelectAudio = playerHandle::selectAudioTrack,
                onSelectSubtitles = playerHandle::selectSubtitleTrack,
                onClose = { isChoosingTracks = false },
            )
        }
    }
}

private val PlayerHandle.State.isActive: Boolean
    get() = this == PlayerHandle.State.BUFFERING || this == PlayerHandle.State.READY

private data class NextEpisode(
    val title: String,
    val mediaLinkId: MediaLinkId,
)

private suspend fun fetchMetadata(
    client: AnyStreamClient,
    mediaLinkId: MediaLinkId,
): MediaLookupResponse? = fetchOrNull { client.library.findMediaLink(mediaLinkId).metadata }

private suspend fun fetchNextEpisode(
    client: AnyStreamClient,
    episode: Episode,
): NextEpisode? {
    val play = fetchOrNull { client.library.lookupMedia(episode.id) }?.toPlayModel() ?: return null
    return NextEpisode("S${episode.seasonNumber} E${episode.number} · ${episode.name}", play.mediaLinkId)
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

private fun MediaLookupResponse.playerTitle(): String? {
    val item = when (this) {
        is MovieResponse -> toMediaItem()
        is EpisodeResponse -> toMediaItem(concise = true)
        else -> return null
    }
    return listOfNotNull(item.contentTitle, item.subtitle1, item.subtitle2).joinToString(" · ")
}

@Composable
private fun PlayerPanel(
    message: String,
    modifier: Modifier = Modifier,
    buttons: @Composable RowScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .padding(26.dp)
            .background(Color.Black.copy(alpha = .8f), RoundedCornerShape(12.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text(
            text = message,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), content = buttons)
    }
}
