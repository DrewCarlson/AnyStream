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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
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

internal const val LOADING = "Loading"

private val TOP_SCRIM = Color.Black.copy(alpha = 0.75f)

private val BOTTOM_SCRIM = Color.Black.copy(alpha = 0.8f)

/** Behind buttons on the picture itself, which can be bright. */
private val BUTTON_SCRIM = Color.Black.copy(alpha = 0.55f)

internal val SECONDARY_TEXT = Color.White.copy(alpha = 0.65f)

private val CENTER_PLAY_SIZE = 72.dp

/** Goes around the button in the middle. */
private val CENTER_SPINNER_SIZE = 80.dp

/** Below it the options are in a row of their own. */
private val WIDE_CONTROLS_WIDTH = 600.dp

private val DIGIT = Regex("\\d")

/** Above the position, the buttons on the picture are closer to it. */
internal val CONTROLS_TOP_PADDING = Space.m

/** Leaves room for a notch, rounded corners, the bars of the system and the margin of a TV. */
@Composable
internal fun Modifier.playerPadding(
    sides: WindowInsetsSides,
    isTelevision: Boolean,
    insets: WindowInsets = WindowInsets.safeDrawing,
): Modifier {
    // The controls keep 16 dp to the sides by themselves.
    val side = if (isTelevision) TV_SIDE_MARGIN - 16.dp else 0.dp
    val margin = if (isTelevision) TV_MARGIN else 0.dp
    return padding(insets.add(WindowInsets(side, margin, side, margin)).only(sides).asPaddingValues())
}

/** Leaves the same room on both sides, so the middle of the content stays the middle of the window next to a camera cutout. */
@Composable
private fun Modifier.symmetricPadding(insets: WindowInsets): Modifier {
    val padding = insets.asPaddingValues()
    val direction = LocalLayoutDirection.current
    return padding(horizontal = maxOf(padding.calculateLeftPadding(direction), padding.calculateRightPadding(direction)))
}

/**
 * @param subtitle which episode it is.
 * @param onShowCast null when there is no TV.
 */
@Composable
internal fun PlayerTopBar(
    title: String?,
    isVisible: Boolean,
    isTelevision: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onShowDevices: (() -> Unit)? = null,
    onShowCast: (() -> Unit)? = null,
    isCasting: Boolean = false,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    AnimatedVisibility(
        visible = isVisible,
        modifier = modifier,
        enter = playerFadeIn(),
        exit = playerFadeOut(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(TOP_SCRIM, Color.Transparent)))
                .playerPadding(WindowInsetsSides.Horizontal + WindowInsetsSides.Top, isTelevision, insets)
                .padding(horizontal = Space.m)
                .padding(top = Space.xs, bottom = Space.xl),
            horizontalArrangement = Arrangement.spacedBy(Space.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = Space.xs)) {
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
                        style = MaterialTheme.typography.bodyMedium,
                        color = SECONDARY_TEXT,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            AirPlayButton()
            onShowCast?.let { PlayerButton(if (isCasting) Icons.Rounded.CastConnected else Icons.Rounded.Cast, CAST_LABEL, onClick = it) }
            onShowDevices?.let { PlayerButton(Icons.Rounded.Devices, "Devices and watch together", onClick = it) }
            PlayerButton(Icons.Rounded.Close, CLOSE_PLAYER, onClick = onClose)
        }
    }
}

/**
 * What is in the middle of the window: that it is loading and, for fingers, the buttons around it. The [PlayerBottomBar] has them
 * otherwise.
 *
 * @param areButtonsVisible only matters with [hasButtons].
 */
@Composable
internal fun PlayerCenter(
    playerHandle: PlayerHandle,
    episodes: AdjacentEpisodes,
    hasButtons: Boolean,
    areButtonsVisible: Boolean,
    isLoading: Boolean,
    playFocus: FocusRequester,
    onSkip: (isForward: Boolean) -> Unit,
    onPlayEpisode: (MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    Box(contentAlignment = Alignment.Center, modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = hasButtons && areButtonsVisible,
            enter = playerFadeIn(),
            exit = playerFadeOut(),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().symmetricPadding(insets)) {
                PlaybackButtons(playerHandle, episodes, playFocus, onSkip, onPlayEpisode, isOnPicture = true)
            }
        }
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.semantics { contentDescription = LOADING }.size(if (hasButtons) CENTER_SPINNER_SIZE else 48.dp),
                color = Color.White,
                strokeWidth = 3.dp,
            )
        }
    }
}

/** What tapping twice or more at a side has done, on that side. */
@Composable
internal fun SeekHint(
    seek: TapSeek,
    modifier: Modifier = Modifier,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xxs, Alignment.CenterVertically),
        modifier = modifier
            // Screen readers use the buttons instead.
            .clearAndSetSemantics {}
            .playerPadding(WindowInsetsSides.Horizontal, isTelevision = false, insets)
            .padding(horizontal = Space.xl)
            .size(112.dp)
            .background(BUTTON_SCRIM, Corners.full),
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
 * @param hasCenteredButtons whether the [PlayerCenter] has those for playback.
 * @param scrubbed where the user moves the position to, from 0 to 1. Only read where it is shown.
 * @param onSkip for 10 seconds.
 * @param playFocus is on the button that starts and stops.
 * @param onToggleFullscreen null where the picture always fills the screen.
 */
@Composable
internal fun PlayerBottomBar(
    playerHandle: PlayerHandle,
    episodes: AdjacentEpisodes,
    isVisible: Boolean,
    areButtonsVisible: Boolean,
    hasCenteredButtons: Boolean,
    isTelevision: Boolean,
    scrubbed: () -> Float?,
    focus: PlayerFocusState,
    prompt: PromptState,
    playFocus: FocusRequester,
    onScrub: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    onSkip: (isForward: Boolean) -> Unit,
    onPlayEpisode: (MediaLinkId) -> Unit,
    onShowOptions: () -> Unit,
    modifier: Modifier = Modifier,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    AnimatedVisibility(
        visible = isVisible,
        modifier = modifier,
        enter = playerFadeIn(),
        exit = playerFadeOut(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, BOTTOM_SCRIM)))
                .playerPadding(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom, isTelevision, insets)
                .padding(horizontal = Space.m)
                .padding(top = CONTROLS_TOP_PADDING, bottom = Space.xs),
        ) {
            val isWide = LocalWindowInfo.current.containerDpSize.width >= WIDE_CONTROLS_WIDTH
            Timeline(
                playerHandle = playerHandle,
                scrubbed = scrubbed,
                onScrub = onScrub,
                onSeek = onSeek,
                hasEndTime = isWide && !hasCenteredButtons,
                modifier = Modifier
                    .focusRequester(prompt.seekBar)
                    .onFocusChanged { focus.onPartFocusChanged(PlayerFocus.SEEK_BAR, it.hasFocus) }
                    .focusProperties {
                        // The times next to the bar move its middle away from the button.
                        up = when {
                            prompt.isShown -> prompt.focusRequester
                            areButtonsVisible && hasCenteredButtons -> playFocus
                            else -> FocusRequester.Default
                        }
                        down = if (areButtonsVisible && !hasCenteredButtons) playFocus else FocusRequester.Default
                    },
            )

            if (areButtonsVisible) {
                val playback = @Composable { PlaybackButtons(playerHandle, episodes, playFocus, onSkip, onPlayEpisode) }
                val options = @Composable { OptionButtons(onShowOptions, isFullscreen, onToggleFullscreen) }
                if (isWide && !hasCenteredButtons) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.weight(1f))
                        playback()
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) { options() }
                    }
                } else {
                    if (!hasCenteredButtons) playback()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { EndTime(playerHandle, scrubbed) }
                        options()
                    }
                }
            }
        }
    }
}

@Composable
private fun Timeline(
    playerHandle: PlayerHandle,
    scrubbed: () -> Float?,
    onScrub: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    hasEndTime: Boolean,
    modifier: Modifier = Modifier,
) {
    val duration by playerHandle.durationFlow.collectAsState()
    val progress = playerHandle.progressPercentFlow.collectAsState()
    val buffered = playerHandle.bufferProgressPercentFlow.collectAsState()
    val markers by playerHandle.markersFlow.collectAsState()
    val previews by playerHandle.previewsFlow.collectAsState()
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
        PositionLabel(playerHandle, scrubbed)
        SeekBar(
            progress = { progress.value },
            buffered = { buffered.value },
            scrubbed = scrubbed,
            onScrub = onScrub,
            onSeek = onSeek,
            modifier = Modifier.weight(1f),
            duration = duration,
            markers = markers,
            frameAt = remember(previews) { previews?.let { it::frameAt } },
        )
        TimeLabel(duration.formatted())
        if (hasEndTime) EndTime(playerHandle, scrubbed)
    }
}

@Composable
private fun PlayerHandle.shownPosition(scrubbed: () -> Float?): Duration {
    val progress by progressFlow.collectAsState()
    val duration by durationFlow.collectAsState()
    return scrubbed()?.let(duration::at) ?: progress
}

/** On its own, because it changes all the time. */
@Composable
private fun PositionLabel(
    playerHandle: PlayerHandle,
    scrubbed: () -> Float?,
) {
    val position = playerHandle.shownPosition(scrubbed)
    val duration by playerHandle.durationFlow.collectAsState()
    Box {
        // The digits have different widths, the bar would move with every second.
        val widest = maxOf(position, duration).formatted().replace(DIGIT, "0")
        TimeLabel(widest, Modifier.alpha(0f).clearAndSetSemantics {})
        TimeLabel(position.formatted())
    }
}

@Composable
private fun TimeLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(text, color = Color.White, style = MaterialTheme.typography.bodySmall, maxLines = 1, modifier = modifier)
}

@Composable
private fun EndTime(
    playerHandle: PlayerHandle,
    scrubbed: () -> Float?,
) {
    val position = playerHandle.shownPosition(scrubbed)
    val duration by playerHandle.durationFlow.collectAsState()
    val speed by playerHandle.speedFlow.collectAsState()
    val text = playingTimeLeft(position, duration, speed.toDouble())?.let { endTimeLabel(it) } ?: return
    Text(text, color = SECONDARY_TEXT, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun OptionButtons(
    onShowOptions: () -> Unit,
    isFullscreen: Boolean,
    onToggleFullscreen: (() -> Unit)?,
) {
    PlayerButton(Icons.Outlined.Settings, PLAYBACK_OPTIONS, onClick = onShowOptions)
    onToggleFullscreen?.let {
        PlayerButton(
            icon = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
            name = if (isFullscreen) "Exit full screen" else "Full screen",
            onClick = it,
        )
    }
}

/** @param isOnPicture then they are larger and darken what is behind them. */
@Composable
private fun PlaybackButtons(
    playerHandle: PlayerHandle,
    episodes: AdjacentEpisodes,
    playFocus: FocusRequester,
    onSkip: (isForward: Boolean) -> Unit,
    onPlayEpisode: (MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
    isOnPicture: Boolean = false,
) {
    val canSkipForward by playerHandle.canSkipForward.collectAsState()
    val canSkipBackward by playerHandle.canSkipBackward.collectAsState()
    val playWhenReady by playerHandle.playWhenReadyFlow.collectAsState()
    val playerState by playerHandle.stateFlow.collectAsState()
    val isPlaying = playWhenReady && playerState != PlayerHandle.State.ENDED
    val hasOtherEpisodes = episodes != AdjacentEpisodes()
    val skipSize = if (isOnPicture) 56.dp else PLAYER_BUTTON_SIZE
    val background = if (isOnPicture) BUTTON_SCRIM else Color.Transparent

    CenteredRow(maxGap = if (isOnPicture) Space.xl else Space.xs, modifier = modifier) {
        if (hasOtherEpisodes) {
            EpisodeSkipButton(episodes.previous, isNext = false, background) { onPlayEpisode(it.mediaLinkId) }
        }
        PlayerButton(
            icon = Icons.Rounded.Replay10,
            name = "Go back 10 seconds",
            onClick = { onSkip(false) },
            size = skipSize,
            iconSize = PLAYBACK_ICON_SIZE,
            isEnabled = canSkipBackward,
            background = background,
        )
        PlayerButton(
            icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            name = if (isPlaying) "Pause" else "Play",
            onClick = playerHandle::togglePlayingOrReplay,
            modifier = Modifier.focusRequester(playFocus),
            size = if (isOnPicture) CENTER_PLAY_SIZE else 56.dp,
            iconSize = if (isOnPicture) 52.dp else 44.dp,
            background = background,
        )
        PlayerButton(
            icon = Icons.Rounded.Forward10,
            name = "Go forward 10 seconds",
            onClick = { onSkip(true) },
            size = skipSize,
            iconSize = PLAYBACK_ICON_SIZE,
            isEnabled = canSkipForward,
            background = background,
        )
        if (hasOtherEpisodes) {
            EpisodeSkipButton(episodes.next, isNext = true, background) { onPlayEpisode(it.mediaLinkId) }
        }
    }
}

/**
 * Keeps the middle one of its children in the middle, also when there isn't enough space for all of them. Those at the same distance
 * from it need the same width.
 */
@Composable
private fun CenteredRow(
    maxGap: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val placeables = measurables.map { it.measure(Constraints()) }
        val contentWidth = placeables.sumOf { it.width }
        val gaps = (placeables.size - 1).coerceAtLeast(1)
        val gap = if (constraints.hasBoundedWidth) {
            ((constraints.maxWidth - contentWidth) / gaps).coerceIn(0, maxGap.roundToPx())
        } else {
            maxGap.roundToPx()
        }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(contentWidth + gap * gaps, height) {
            var x = 0
            placeables.forEach {
                it.placeRelative(x, (height - it.height) / 2)
                x += it.width + gap
            }
        }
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
