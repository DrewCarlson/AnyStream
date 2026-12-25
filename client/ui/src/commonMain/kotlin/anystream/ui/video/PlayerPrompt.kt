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
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import anystream.client.SkipMode
import anystream.models.MediaLinkId
import anystream.models.findCreditsStart
import anystream.presentation.player.ButtonReveal
import anystream.presentation.player.PlayNext
import anystream.presentation.player.SkipOffer
import anystream.presentation.player.UpNextOffer
import anystream.presentation.player.skipLabel
import anystream.presentation.player.skipTarget
import anystream.presentation.player.skippedLabel
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.prefersReducedMotion
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Duration

/** What the rest of the player has to know about the buttons of the [PlayerPrompt]. */
@Stable
internal class PromptState {
    /** Is on the first button while [isShown]. */
    val focusRequester = FocusRequester()

    /** Below them while the controls are visible. */
    val seekBar = FocusRequester()

    /** How much of the lower end of the picture they need, zero without them. */
    var height: Dp by mutableStateOf(0.dp)

    val isShown: Boolean get() = height > 0.dp

    /** They got the focus without the user, so the keys still belong to the picture. */
    var hasTakenFocus by mutableStateOf(false)

    /** The mouse is over them. */
    var isHovered by mutableStateOf(false)
}

/**
 * Offers to skip an intro, recap, credits or what plays before a movie, and starts [next] at the end of what [playerHandle]
 * plays unless the user objects. It has to be created again for everything that is played.
 *
 * The buttons show themselves for some seconds, and then whenever the controls are visible.
 *
 * @param nextOffer belongs to what is played, like the prompt.
 * @param isUpNextShown see [UpNextScreen], which takes the place of the buttons.
 * @param startsNext whether [next] may start by itself.
 * @param isBlocked while something else needs the attention of the user.
 * @param controlsHeight null while the controls are hidden, the buttons are at the lower end of the picture then.
 * @param usesKeys then the first button takes the focus when it shows itself, unless the user is somewhere in the controls.
 * @param intro while something plays before the movie.
 * @param onSkip has to seek to this position.
 * @param onStartNext at the end, without the user.
 * @param onPlayNext when the user wants it.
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
    controlsHeight: Dp?,
    isTelevision: Boolean,
    usesKeys: Boolean,
    skipMode: SkipMode,
    focus: PlayerFocusState,
    state: PromptState,
    onSkip: (position: Duration, isByUser: Boolean) -> Unit,
    onStartNext: () -> Unit,
    onPlayNext: () -> Unit,
    modifier: Modifier = Modifier,
    intro: CinemaIntro? = null,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    var skipOffer by remember { mutableStateOf(SkipOffer()) }
    val currentNext by rememberUpdatedState(next)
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
            snapshotFlow { currentNext != null },
        ) { (position, duration, state), markers, hasNext ->
            nextOffer.update(position, duration, state == PlayerHandle.State.ENDED, markers.findCreditsStart(duration))
            skipOffer
                .update(
                    markers = markers,
                    position = position,
                    duration = duration,
                    hasUpNext = hasNext,
                    mode = skipMode,
                    // A player that is still opening the media would ignore the new position.
                    canSkip = state == PlayerHandle.State.READY,
                )?.let { currentOnSkip(it.end, false) }
        }.collect()
    }
    val playerState by playerHandle.stateFlow.collectAsState()
    val isPlaying by playerHandle.playWhenReadyFlow.collectAsState()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val isInForeground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val offered = next?.takeIf { nextOffer.isVisible && !isBlocked }
    val canStart = startsNext && !nextOffer.isAsking && isInForeground
    val isCountingDown = offered != null && canStart && playerState == PlayerHandle.State.ENDED && isPlaying
    val currentOnStart by rememberUpdatedState(onStartNext)
    LaunchedEffect(isCountingDown) {
        if (isCountingDown) {
            nextOffer.countDown()
            currentOnStart()
        }
    }

    val introReveal = remember { ButtonReveal().apply { start() } }
    val reveal = if (intro != null) introReveal else skipOffer.reveal
    val canShow = !isUpNextShown && !isBlocked && !isInPictureInPicture
    val marker = skipOffer.marker
    val actions: List<PillAction> = when {
        !canShow -> {
            emptyList()
        }

        intro != null -> {
            listOfNotNull(
                PillAction("Skip", Icons.Rounded.SkipNext, intro::skip),
                PillAction("Skip all", Icons.Rounded.FastForward, intro::skipAll).takeIf { intro.hasMore },
            )
        }

        marker != null -> {
            val skip = {
                reveal.end()
                onSkip(marker.skipTarget(playerHandle.durationFlow.value), true)
            }
            listOf(PillAction(marker.skipLabel, Icons.Rounded.FastForward, skip))
        }

        next != null && nextOffer.isWatchedToEnd -> {
            listOf(PillAction("Next ${next.kind}", Icons.Rounded.SkipNext, onPlayNext))
        }

        else -> {
            emptyList()
        }
    }
    val isShown = actions.isNotEmpty() && (areControlsVisible || reveal.isActive)
    val hovers = remember { MutableInteractionSource() }
    val isHovered by hovers.collectIsHoveredAsState()
    var isPressed by remember { mutableStateOf(false) }
    // It was on the button that was there before, so nobody has chosen this one.
    var hasOldFocus by remember { mutableStateOf(false) }
    LaunchedEffect(marker) { hasOldFocus = focus.isInPrompt }
    val isChosen = isHovered || isPressed || (focus.isInPrompt && !state.hasTakenFocus && !hasOldFocus)
    val isHeld by rememberUpdatedState(!isShown || isChosen || !isPlaying || playerState != PlayerHandle.State.READY)
    if (reveal.isActive) LaunchedEffect(reveal) { reveal.countDown { isHeld } }

    val lowest = insets.asPaddingValues().calculateBottomPadding() + Space.m + if (isTelevision) TV_MARGIN else 0.dp
    val target = if (controlsHeight == null) lowest else (controlsHeight - CONTROLS_TOP_PADDING).coerceAtLeast(lowest)
    val bottom = animateDpAsState(target, if (prefersReducedMotion()) snap() else Motion.enter())
    SideEffect {
        state.height = if (isShown) target + PLAYER_BUTTON_SIZE + Space.xs else 0.dp
        state.isHovered = isHovered && isShown
    }

    Box(
        contentAlignment = Alignment.BottomEnd,
        modifier = modifier
            .playerPadding(WindowInsetsSides.Horizontal, isTelevision, insets)
            .padding(horizontal = Space.m)
            .graphicsLayer { translationY = -bottom.value.toPx() },
    ) {
        AnimatedVisibility(visible = isShown, enter = playerFadeIn(), exit = playerFadeOut()) {
            // They stay the same while they fade out, but can't be pressed anymore.
            val shown = remember { ShownActions(actions) }
            if (isShown) shown.actions = actions
            val currentIsShown by rememberUpdatedState(isShown)
            Row(
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                modifier = Modifier
                    .hoverable(hovers)
                    // The times next to the bar move it away from the buttons.
                    .focusProperties { down = if (areControlsVisible) state.seekBar else FocusRequester.Default }
                    .onFocusChanged {
                        if (!it.hasFocus) {
                            state.hasTakenFocus = false
                            hasOldFocus = false
                        }
                        focus.onPartFocusChanged(PlayerFocus.SKIP_BUTTON, it.hasFocus)
                    },
            ) {
                shown.actions.forEachIndexed { index, action ->
                    val isMain = index == 0
                    val isRevealed = isMain && reveal.isActive
                    PlayerPill(
                        label = action.label,
                        icon = action.icon,
                        isHighlighted = isRevealed,
                        timeLeft = if (isRevealed) reveal::share else null,
                        onClick = { if (currentIsShown) action.onClick() },
                        onPressChange = { isPressed = it },
                        modifier = if (isMain) {
                            // Read out when it shows itself, not every time the controls bring it back.
                            Modifier.focusRequester(state.focusRequester).semantics { if (isRevealed) liveRegion = LiveRegionMode.Polite }
                        } else {
                            // Only the user moves the focus there.
                            Modifier.onFocusChanged {
                                if (it.isFocused) {
                                    state.hasTakenFocus = false
                                    hasOldFocus = false
                                }
                            }
                        },
                    )
                }
            }
            // Removing them doesn't always report that they have lost the focus.
            DisposableEffect(Unit) { onDispose { state.hasTakenFocus = false } }
            val takesFocus = isShown && reveal.isActive && usesKeys
            LaunchedEffect(takesFocus, areControlsVisible) {
                if (takesFocus && focus.current == PlayerFocus.PLAYER) {
                    state.hasTakenFocus = true
                    state.focusRequester.requestFocus()
                }
            }
        }
        val notice = skipOffer.skipped?.takeIf { canShow && !isShown }
        if (notice != null) {
            Text(
                text = notice.skippedLabel,
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .fadesIn()
                    .background(PILL_COLOR, CircleShape)
                    .padding(horizontal = Space.m, vertical = Space.xs)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private class ShownActions(
    var actions: List<PillAction>,
)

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
        iconSize = PLAYBACK_ICON_SIZE,
        background = background,
    )
}
