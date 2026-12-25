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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.client.cast.CAST_LABEL
import anystream.models.MediaLinkId
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.playingTimeLeft
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.TV_SIDE_MARGIN
import anystream.ui.util.endTimeLabel
import anystream.util.formatted
import kotlin.time.Duration

internal const val PLAYBACK_OPTIONS = "Playback options"

internal const val REPORT_PROBLEM = "Report a problem"

internal const val CLOSE_PLAYER = "Close player"

private val SCRIM = Color.Black.copy(alpha = 0.8f)

private val fade = tween<Float>(durationMillis = 200)

/** Leaves room for a notch, rounded corners, the bars of the system and the margin of a TV. */
@Composable
internal fun Modifier.playerPadding(
    sides: WindowInsetsSides,
    isTelevision: Boolean,
): Modifier {
    // The controls keep 16 dp to the sides by themselves.
    val side = if (isTelevision) TV_SIDE_MARGIN - 16.dp else 0.dp
    val margin = if (isTelevision) TV_MARGIN else 0.dp
    val insets = WindowInsets.safeDrawing.add(WindowInsets(side, margin, side, margin))
    return padding(insets.only(sides).asPaddingValues())
}

/**
 * @param subtitle which episode it is.
 * @param onShowCast null when there is no TV.
 * @param onToggleFullscreen null where the picture always fills the screen.
 */
@Composable
internal fun PlayerTopBar(
    title: String?,
    isVisible: Boolean,
    isTelevision: Boolean,
    onShowOptions: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onShowDevices: (() -> Unit)? = null,
    onShowCast: (() -> Unit)? = null,
    isCasting: Boolean = false,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = isVisible,
        modifier = modifier,
        enter = fadeIn(fade),
        exit = fadeOut(fade),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(SCRIM, Color.Transparent)))
                .playerPadding(WindowInsetsSides.Horizontal + WindowInsetsSides.Top, isTelevision)
                .padding(horizontal = Space.m)
                .padding(top = Space.xs, bottom = Space.xl),
            horizontalArrangement = Arrangement.spacedBy(Space.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerButton(Icons.Rounded.Close, CLOSE_PLAYER, onClick = onClose)

            Column(Modifier.weight(1f).padding(horizontal = Space.xs)) {
                Text(
                    text = title.orEmpty(),
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            AirPlayButton()
            onShowCast?.let { PlayerButton(if (isCasting) Icons.Rounded.CastConnected else Icons.Rounded.Cast, CAST_LABEL, onClick = it) }
            onShowDevices?.let { PlayerButton(Icons.Rounded.Devices, "Devices and watching together", onClick = it) }
            PlayerButton(Icons.Rounded.Settings, PLAYBACK_OPTIONS, onClick = onShowOptions)
            onToggleFullscreen?.let {
                PlayerButton(
                    icon = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    name = if (isFullscreen) "Leave full screen" else "Full screen",
                    onClick = it,
                )
            }
        }
    }
}

/** In the middle of the picture, where thumbs reach the buttons. Otherwise they are in the [PlayerBottomBar]. */
@Composable
internal fun PlayerCenterButtons(
    playerHandle: PlayerHandle,
    episodes: AdjacentEpisodes,
    isVisible: Boolean,
    playFocus: FocusRequester,
    onSkip: (isForward: Boolean) -> Unit,
    onPlayEpisode: (MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = isVisible,
        modifier = modifier,
        enter = fadeIn(fade),
        exit = fadeOut(fade),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.3f))
                .playerPadding(WindowInsetsSides.Horizontal, isTelevision = false)
                .padding(horizontal = Space.m),
        ) {
            PlaybackButtons(playerHandle, episodes, playFocus, onSkip, onPlayEpisode, isLarge = true)
        }
    }
}

/** What tapping twice or more at a side has done, on that side. */
@Composable
internal fun SeekHint(
    seek: TapSeek,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xxs, Alignment.CenterVertically),
        modifier = modifier
            // Screen readers use the buttons instead.
            .clearAndSetSemantics {}
            .playerPadding(WindowInsetsSides.Horizontal, isTelevision = false)
            .padding(horizontal = Space.xl)
            .size(112.dp)
            .background(Color.Black.copy(alpha = 0.6f), Corners.full),
    ) {
        Icon(
            imageVector = if (seek.isForward) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(32.dp),
        )
        Text(
            text = "${(KEY_SEEK_STEP * seek.steps).inWholeSeconds} s",
            color = Color.White,
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

/**
 * @param areButtonsVisible without them only the position is shown.
 * @param scrubbed where the user moves the position to, from 0 to 1.
 * @param onSkip for 10 seconds.
 * @param playFocus is on the button that starts and stops.
 */
@Composable
internal fun PlayerBottomBar(
    playerHandle: PlayerHandle,
    episodes: AdjacentEpisodes,
    isVisible: Boolean,
    areButtonsVisible: Boolean,
    isTelevision: Boolean,
    scrubbed: Float?,
    focus: PlayerFocusState,
    playFocus: FocusRequester,
    onScrub: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    onSkip: (isForward: Boolean) -> Unit,
    onPlayEpisode: (MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = isVisible,
        modifier = modifier,
        enter = fadeIn(fade),
        exit = fadeOut(fade),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, SCRIM)))
                .playerPadding(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom, isTelevision)
                .padding(horizontal = Space.m)
                .padding(top = Space.l, bottom = Space.s),
        ) {
            val progress by playerHandle.progressFlow.collectAsState()
            val progressPercent by playerHandle.progressPercentFlow.collectAsState()
            val bufferProgressPercent by playerHandle.bufferProgressPercentFlow.collectAsState()
            val duration by playerHandle.durationFlow.collectAsState()
            val markers by playerHandle.markersFlow.collectAsState()
            val previews by playerHandle.previewsFlow.collectAsState()
            SeekBar(
                progress = progressPercent,
                buffered = bufferProgressPercent,
                scrubbed = scrubbed,
                onScrub = onScrub,
                onSeek = onSeek,
                modifier = Modifier.onFocusChanged { focus.onPartFocusChanged(PlayerFocus.SEEK_BAR, it.hasFocus) },
                duration = duration,
                markers = markers,
                frameAt = remember(previews) { previews?.let { it::frameAt } },
            )

            val position = scrubbed?.let(duration::at) ?: progress
            val speed by playerHandle.speedFlow.collectAsState()
            Row(Modifier.fillMaxWidth().padding(bottom = Space.xxs), verticalAlignment = Alignment.CenterVertically) {
                TimeLabel(position)
                Spacer(Modifier.weight(1f))
                playingTimeLeft(position, duration, speed.toDouble())?.let { timeLeft ->
                    Text(
                        text = endTimeLabel(timeLeft),
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.weight(1f))
                }
                TimeLabel(duration)
            }

            if (areButtonsVisible) {
                PlaybackButtons(
                    playerHandle = playerHandle,
                    episodes = episodes,
                    playFocus = playFocus,
                    onSkip = onSkip,
                    onPlayEpisode = onPlayEpisode,
                )
            }
        }
    }
}

@Composable
private fun TimeLabel(time: Duration) {
    Text(time.formatted(), color = Color.White, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun PlaybackButtons(
    playerHandle: PlayerHandle,
    episodes: AdjacentEpisodes,
    playFocus: FocusRequester,
    onSkip: (isForward: Boolean) -> Unit,
    onPlayEpisode: (MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
    isLarge: Boolean = false,
) {
    Row(
        modifier = modifier.widthIn(max = 420.dp).fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val canSkipForward by playerHandle.canSkipForward.collectAsState()
        val canSkipBackward by playerHandle.canSkipBackward.collectAsState()
        val playWhenReady by playerHandle.playWhenReadyFlow.collectAsState()
        val playerState by playerHandle.stateFlow.collectAsState()
        val isPlaying = playWhenReady && playerState != PlayerHandle.State.ENDED
        val hasOtherEpisodes = episodes != AdjacentEpisodes()
        val skipSize = if (isLarge) 56.dp else PLAYER_BUTTON_SIZE
        val skipIconSize = if (isLarge) 40.dp else 32.dp

        if (hasOtherEpisodes) EpisodeSkipButton(episodes.previous, isNext = false) { onPlayEpisode(it.mediaLinkId) }
        PlayerButton(
            icon = Icons.Rounded.Replay10,
            name = "Go back 10 seconds",
            onClick = { onSkip(false) },
            size = skipSize,
            iconSize = skipIconSize,
            isEnabled = canSkipBackward,
        )
        PlayerButton(
            icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            name = if (isPlaying) "Pause" else "Play",
            onClick = playerHandle::togglePlayingOrReplay,
            modifier = Modifier.focusRequester(playFocus),
            size = if (isLarge) 72.dp else 60.dp,
            iconSize = if (isLarge) 56.dp else 44.dp,
        )
        PlayerButton(
            icon = Icons.Rounded.Forward10,
            name = "Go forward 10 seconds",
            onClick = { onSkip(true) },
            size = skipSize,
            iconSize = skipIconSize,
            isEnabled = canSkipForward,
        )
        if (hasOtherEpisodes) EpisodeSkipButton(episodes.next, isNext = true) { onPlayEpisode(it.mediaLinkId) }
    }
}

internal fun PlayerHandle.playOrReplay() {
    if (stateFlow.value == PlayerHandle.State.ENDED) seekByUser(Duration.ZERO)
    play()
}

/** At the end [PlayerHandle.playWhenReadyFlow] is still true. */
internal fun PlayerHandle.togglePlayingOrReplay() {
    if (playWhenReadyFlow.value && stateFlow.value != PlayerHandle.State.ENDED) pause() else playOrReplay()
}
