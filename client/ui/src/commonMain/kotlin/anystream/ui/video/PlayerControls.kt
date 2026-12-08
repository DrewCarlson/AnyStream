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
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.presentation.player.AdjacentEpisodes
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_backward
import anystream.ui.generated.resources.ic_forward
import anystream.ui.generated.resources.ic_pause
import anystream.ui.generated.resources.ic_play
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.TV_SIDE_MARGIN
import anystream.util.formatted
import org.jetbrains.compose.resources.painterResource
import kotlin.time.Duration

internal const val PLAYBACK_OPTIONS = "Playback options"

internal const val REPORT_PROBLEM = "Report a problem"

private val CONTROLS_BACKGROUND = Color(0xFF181A20).copy(alpha = 0.6f)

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

@Composable
internal fun PlayerTopBar(
    title: String?,
    isVisible: Boolean,
    isTelevision: Boolean,
    onShowOptions: () -> Unit,
    onClose: () -> Unit,
    onReportProblem: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onShowDevices: (() -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = isVisible,
        modifier = modifier,
        enter = slideInVertically { -it },
        exit = slideOutVertically { -it },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CONTROLS_BACKGROUND)
                .playerPadding(WindowInsetsSides.Horizontal + WindowInsetsSides.Top, isTelevision)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerButton(
                icon = rememberVectorPainter(Icons.Rounded.ArrowDropDown),
                name = "Pause and minimize player",
                onClick = onClose,
                iconSize = 38.dp,
            )

            Text(
                text = title.orEmpty(),
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            onShowDevices?.let {
                PlayerButton(
                    icon = rememberVectorPainter(Icons.Rounded.Devices),
                    name = "Devices and watching together",
                    onClick = it,
                    iconSize = 30.dp,
                )
            }

            if (onReportProblem != null) {
                PlayerButton(
                    icon = rememberVectorPainter(Icons.Rounded.Flag),
                    name = REPORT_PROBLEM,
                    onClick = onReportProblem,
                    iconSize = 30.dp,
                )
            }

            AirPlayButton()

            PlayerButton(
                icon = rememberVectorPainter(Icons.Rounded.Settings),
                name = PLAYBACK_OPTIONS,
                onClick = onShowOptions,
                iconSize = 32.dp,
            )

            PlayerButton(
                icon = rememberVectorPainter(Icons.Rounded.Close),
                name = "Stop playback and close player",
                onClick = onClose,
                iconSize = 34.dp,
            )
        }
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
        enter = slideInVertically { it },
        exit = slideOutVertically { it },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .background(CONTROLS_BACKGROUND)
                .playerPadding(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom, isTelevision)
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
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

            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                TimeLabel(scrubbed?.let(duration::at) ?: progress)
                Spacer(Modifier.weight(1f))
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

        if (hasOtherEpisodes) EpisodeSkipButton(episodes.previous, isNext = false) { onPlayEpisode(it.mediaLinkId) }
        PlayerButton(
            icon = painterResource(Res.drawable.ic_backward),
            name = "Go back 10 seconds",
            onClick = { onSkip(false) },
            isEnabled = canSkipBackward,
        )
        PlayerButton(
            icon = painterResource(if (isPlaying) Res.drawable.ic_pause else Res.drawable.ic_play),
            name = if (isPlaying) "Pause" else "Play",
            onClick = playerHandle::togglePlayingOrReplay,
            modifier = Modifier.focusRequester(playFocus),
            size = 60.dp,
            iconSize = 42.dp,
        )
        PlayerButton(
            icon = painterResource(Res.drawable.ic_forward),
            name = "Go forward 10 seconds",
            onClick = { onSkip(true) },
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
