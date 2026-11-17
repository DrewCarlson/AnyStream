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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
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
import anystream.models.api.UpNext
import anystream.presentation.player.NEXT_EPISODE_COUNTDOWN
import anystream.presentation.player.NextEpisodeOffer
import anystream.presentation.player.title
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_next
import anystream.ui.util.noRippleClickable
import kotlinx.coroutines.flow.combine
import org.jetbrains.compose.resources.painterResource

/**
 * Offers [next] at the end of what [playerHandle] plays, and starts it unless the user objects.
 * It has to be created again for every episode.
 *
 * @param isBlocked while something else needs the attention of the user.
 */
@Composable
internal fun NextEpisodePrompt(
    playerHandle: PlayerHandle,
    next: UpNext,
    isBlocked: Boolean,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val offer = remember { NextEpisodeOffer() }
    LaunchedEffect(playerHandle) {
        combine(playerHandle.progressFlow, playerHandle.durationFlow, playerHandle.stateFlow, ::Triple)
            .collect { (position, duration, state) -> offer.update(position, duration, state == PlayerHandle.State.ENDED) }
    }
    val playerState by playerHandle.stateFlow.collectAsState()
    val isPlaying by playerHandle.playWhenReadyFlow.collectAsState()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val isInForeground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val isVisible = offer.isVisible && !isBlocked
    val isCountingDown = isVisible && playerState == PlayerHandle.State.ENDED && isPlaying && isInForeground
    val currentOnPlay by rememberUpdatedState(onPlay)
    LaunchedEffect(isCountingDown) {
        if (isCountingDown) {
            offer.countDown()
            currentOnPlay()
        }
    }
    AnimatedVisibility(visible = isVisible, modifier = modifier, enter = fadeIn(), exit = fadeOut()) {
        NextEpisodeCard(next, offer.secondsLeft, onPlay, offer::dismiss)
    }
}

@Composable
private fun NextEpisodeCard(
    next: UpNext,
    secondsLeft: Int?,
    onPlay: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp)
            .widthIn(max = 320.dp)
            .background(Color(0xFF181A20).copy(alpha = 0.9f), RoundedCornerShape(12.dp))
            // Taps next to the buttons don't toggle the controls.
            .pointerInput(Unit) { detectTapGestures {} }
            .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp),
    ) {
        // Screen readers would read every second.
        val announcement = if (secondsLeft == null) "Next episode" else "Next episode in $NEXT_EPISODE_COUNTDOWN seconds"
        Text(
            text = if (secondsLeft == null) "Next episode" else "Next episode in $secondsLeft s",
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
            Button(onClick = onPlay) { Text("Play now", color = Color.White) }
            TextButton(onClick = onDismiss) { Text("Dismiss", color = Color.White) }
        }
    }
}

/** Keeps its place without an [episode], so the other controls stay in the center. */
@Composable
internal fun EpisodeSkipButton(
    episode: UpNext?,
    isNext: Boolean,
    onPlay: (UpNext) -> Unit,
) {
    if (episode == null) return Spacer(Modifier.size(24.dp))
    Icon(
        painter = painterResource(Res.drawable.ic_next),
        contentDescription = "${if (isNext) "Next" else "Previous"} episode, ${episode.title}",
        tint = Color.White,
        modifier = Modifier
            .alpha(0.8f)
            .size(24.dp)
            .rotate(if (isNext) 0f else 180f)
            .noRippleClickable { onPlay(episode) },
    )
}
