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
package anystream.ui.video

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import anystream.client.SkipMode
import anystream.models.MediaLinkId
import anystream.models.MediaMarkerType
import anystream.models.findCreditsStart
import anystream.presentation.player.PlayNext
import anystream.presentation.player.SkipOffer
import anystream.presentation.player.UpNextOffer
import anystream.presentation.player.skipTarget
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Duration

/**
 * Offers to skip an intro, recap or credits, and starts [next] at the end of what [playerHandle] plays unless
 * the user objects. It has to be created again for everything that is played.
 *
 * @param nextOffer belongs to what is played, like the prompt.
 * @param isUpNextShown see [UpNextScreen], which takes the place of the button.
 * @param startsNext whether [next] may start by itself.
 * @param isBlocked while something else needs the attention of the user.
 * @param onSkip has to seek to this position.
 * @param isTelevision then it takes the focus, unless the user is somewhere in the controls.
 */
@Composable
internal fun PlayerPrompt(
    playerHandle: PlayerHandle,
    mediaLinkId: MediaLinkId,
    next: PlayNext?,
    nextOffer: UpNextOffer,
    isUpNextShown: Boolean,
    startsNext: Boolean,
    isBlocked: Boolean,
    isInPictureInPicture: Boolean,
    areControlsVisible: Boolean,
    isTelevision: Boolean,
    skipMode: SkipMode,
    focus: PlayerFocusState,
    onSkip: (Duration) -> Unit,
    onPlayNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var skipOffer by remember { mutableStateOf(SkipOffer()) }
    val currentNext by rememberUpdatedState(next)
    val currentAreControlsVisible by rememberUpdatedState(areControlsVisible)
    val currentOnSkip by rememberUpdatedState(onSkip)
    LaunchedEffect(playerHandle) {
        // Until then the player reports the end of the previous episode.
        playerHandle.mediaLinkIdFlow.first { it == mediaLinkId }
        launch {
            // Nothing is composed in the background, so the next episode starts with this prompt.
            playerHandle.mediaLinkIdFlow.collect { if (it != mediaLinkId) skipOffer = SkipOffer() }
        }
        combine(
            combine(playerHandle.progressFlow, playerHandle.durationFlow, playerHandle.stateFlow, ::Triple),
            playerHandle.markersFlow,
            snapshotFlow { (currentNext != null) to currentAreControlsVisible },
        ) { (position, duration, state), markers, (hasNext, areControlsVisible) ->
            nextOffer.update(position, duration, state == PlayerHandle.State.ENDED, markers.findCreditsStart(duration))
            skipOffer
                .update(
                    markers = markers,
                    position = position,
                    duration = duration,
                    areControlsVisible = areControlsVisible,
                    hasUpNext = hasNext,
                    mode = skipMode,
                    // A player that is still opening the media would ignore the new position.
                    canSkip = state == PlayerHandle.State.READY,
                )?.let { currentOnSkip(it.end) }
        }.collect()
    }
    val playerState by playerHandle.stateFlow.collectAsState()
    val isPlaying by playerHandle.playWhenReadyFlow.collectAsState()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val isInForeground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val offered = next?.takeIf { nextOffer.isVisible && !isBlocked }
    val skipped = skipOffer.marker?.takeIf { !isUpNextShown && !isBlocked }
    val canStart = startsNext && !nextOffer.isAsking && isInForeground
    val isCountingDown = offered != null && canStart && playerState == PlayerHandle.State.ENDED && isPlaying
    val currentOnPlay by rememberUpdatedState(onPlayNext)
    LaunchedEffect(isCountingDown) {
        if (isCountingDown) {
            nextOffer.countDown()
            currentOnPlay()
        }
    }
    val takesFocus = isTelevision && !areControlsVisible
    val focusRequester = remember { FocusRequester() }
    // They leave at once, a button that fades out could still be pressed.
    Box(modifier.playerPadding(WindowInsetsSides.Horizontal, isTelevision).padding(Space.m)) {
        AnimatedVisibility(visible = skipped != null && !isInPictureInPicture, enter = fadeIn(), exit = ExitTransition.None) {
            if (skipped == null) return@AnimatedVisibility
            SkipButton(
                label = "Skip ${skipped.type.partName}",
                onClick = { onSkip(skipped.skipTarget(playerHandle.durationFlow.value)) },
                focus = focus,
                modifier = Modifier.focusRequester(focusRequester).semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (takesFocus) LaunchedEffect(skipped) { focusRequester.requestFocus() }
        }
        val notice = skipOffer.skipped?.takeIf { !isUpNextShown && skipped == null && !isBlocked && !isInPictureInPicture }
        if (notice != null) {
            Text(
                text = "Skipped ${notice.type.partName}",
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .background(colors.background.copy(alpha = 0.9f), Corners.medium)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private val MediaMarkerType.partName: String get() = name.lowercase()

/** Goes on somewhere else in the video, or behind it. */
@Composable
internal fun SkipButton(
    label: String,
    onClick: () -> Unit,
    focus: PlayerFocusState,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
        contentPadding = PaddingValues(horizontal = Space.l),
        modifier = modifier
            .onFocusChanged { focus.onPartFocusChanged(PlayerFocus.SKIP_BUTTON, it.hasFocus) }
            .focusBorder(CircleShape)
            // A border right at the white button couldn't be seen.
            .padding(4.dp)
            .heightIn(min = 44.dp),
    ) {
        Icon(Icons.Rounded.FastForward, contentDescription = null, modifier = Modifier.padding(end = Space.xs).size(20.dp))
        Text(label, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
    }
}

/** Keeps its place without an [episode], so the other controls stay in the center. */
@Composable
internal fun EpisodeSkipButton(
    episode: PlayNext?,
    isNext: Boolean,
    background: Color,
    onPlay: (PlayNext) -> Unit,
) {
    if (episode == null) return Spacer(Modifier.size(PLAYER_BUTTON_SIZE))
    PlayerButton(
        icon = if (isNext) Icons.Rounded.SkipNext else Icons.Rounded.SkipPrevious,
        name = "${if (isNext) "Next" else "Previous"} ${episode.kind}, ${episode.title}",
        onClick = { onPlay(episode) },
        iconSize = 32.dp,
        background = background,
    )
}
