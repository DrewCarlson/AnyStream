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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import anystream.client.SkipMode
import anystream.models.MediaLinkId
import anystream.models.MediaMarkerType
import anystream.presentation.player.NEXT_EPISODE_COUNTDOWN
import anystream.presentation.player.NextEpisodeOffer
import anystream.presentation.player.PlayNext
import anystream.presentation.player.SkipOffer
import anystream.presentation.player.findFinalCredits
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_next
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import kotlin.time.Duration

/**
 * Offers to skip an intro, recap or credits, or [next] at the end of what [playerHandle] plays, which starts
 * unless the user objects. It has to be created again for everything that is played.
 *
 * @param nextOffer belongs to what is played, like the prompt.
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
    nextOffer: NextEpisodeOffer,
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
            nextOffer.update(position, duration, state == PlayerHandle.State.ENDED, markers.findFinalCredits(duration))
            skipOffer
                .update(
                    markers = markers,
                    position = position,
                    duration = duration,
                    areControlsVisible = areControlsVisible,
                    hasNextEpisode = hasNext,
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
    val skipped = skipOffer.marker?.takeIf { offered == null && !isBlocked }
    val isCountingDown = offered != null && startsNext && playerState == PlayerHandle.State.ENDED && isPlaying && isInForeground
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
    Box(modifier.playerPadding(WindowInsetsSides.Horizontal, isTelevision).padding(horizontal = 16.dp)) {
        AnimatedVisibility(visible = offered != null && !isInPictureInPicture, enter = fadeIn(), exit = ExitTransition.None) {
            if (offered == null) return@AnimatedVisibility
            NextEpisodeCard(
                next = offered,
                secondsLeft = nextOffer.secondsLeft,
                onPlay = onPlayNext,
                onDismiss = nextOffer::dismiss,
                focusRequester = focusRequester,
                modifier = Modifier.onFocusChanged { focus.onPartFocusChanged(PlayerFocus.NEXT_EPISODE, it.hasFocus) },
            )
            if (takesFocus) LaunchedEffect(Unit) { focusRequester.requestFocus() }
        }
        AnimatedVisibility(visible = skipped != null && !isInPictureInPicture, enter = fadeIn(), exit = ExitTransition.None) {
            if (skipped == null) return@AnimatedVisibility
            Button(
                onClick = { onSkip(skipped.end) },
                modifier = Modifier
                    .focusRequester(focusRequester)
                    .onFocusChanged { focus.onPartFocusChanged(PlayerFocus.SKIP_BUTTON, it.hasFocus) }
                    .focusBorder(ButtonDefaults.shape)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) { Text("Skip ${skipped.type.partName}", color = Color.White) }
            if (takesFocus) LaunchedEffect(skipped) { focusRequester.requestFocus() }
        }
        val notice = skipOffer.skipped?.takeIf { offered == null && skipped == null && !isBlocked && !isInPictureInPicture }
        if (notice != null) {
            Text(
                text = "Skipped ${notice.type.partName}",
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .background(Color(0xFF181A20).copy(alpha = 0.9f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private val MediaMarkerType.partName: String get() = name.lowercase()

@Composable
private fun NextEpisodeCard(
    next: PlayNext,
    secondsLeft: Int?,
    onPlay: () -> Unit,
    onDismiss: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .widthIn(max = 320.dp)
            .background(Color(0xFF181A20).copy(alpha = 0.9f), RoundedCornerShape(12.dp))
            // Taps next to the buttons don't toggle the controls.
            .pointerInput(Unit) { detectTapGestures {} }
            .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp),
    ) {
        // Screen readers would read every second.
        val announcement = if (secondsLeft == null) "Next ${next.kind}" else "Next ${next.kind} in $NEXT_EPISODE_COUNTDOWN seconds"
        Text(
            text = if (secondsLeft == null) "Next ${next.kind}" else "Next ${next.kind} in $secondsLeft s",
            color = Color.White.copy(alpha = 0.7f),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.clearAndSetSemantics {
                contentDescription = announcement
                liveRegion = LiveRegionMode.Polite
            },
        )
        Text(
            text = next.title,
            color = Color.White,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onPlay, modifier = Modifier.focusRequester(focusRequester).focusBorder(ButtonDefaults.shape)) {
                Text("Play now", color = Color.White)
            }
            TextButton(onClick = onDismiss, modifier = Modifier.focusBorder(ButtonDefaults.shape)) { Text("Dismiss", color = Color.White) }
        }
    }
}

/** Keeps its place without an [episode], so the other controls stay in the center. */
@Composable
internal fun EpisodeSkipButton(
    episode: PlayNext?,
    isNext: Boolean,
    onPlay: (PlayNext) -> Unit,
) {
    if (episode == null) return Spacer(Modifier.size(PLAYER_BUTTON_SIZE))
    PlayerButton(
        icon = painterResource(Res.drawable.ic_next),
        name = "${if (isNext) "Next" else "Previous"} ${episode.kind}, ${episode.title}",
        onClick = { onPlay(episode) },
        iconModifier = Modifier.rotate(if (isNext) 0f else 180f),
    )
}
