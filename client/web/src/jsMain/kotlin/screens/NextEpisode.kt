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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import anystream.components.activity.BiIcon
import anystream.components.media.count
import anystream.playerMediaLinkId
import anystream.presentation.player.NEXT_EPISODE_COUNTDOWN
import anystream.presentation.player.PlayNext
import anystream.presentation.player.STILL_WATCHING
import anystream.presentation.player.UpNextOffer
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text

/** Calls [onPlay] after the count down of [offer] unless the user objects. */
@Composable
fun CountDownEffect(
    offer: UpNextOffer,
    canCountDown: Boolean,
    onPlay: () -> Unit,
) {
    val isCountingDown = canCountDown && offer.isVisible && !offer.isAsking
    val currentOnPlay by rememberUpdatedState(onPlay)
    LaunchedEffect(isCountingDown) {
        if (isCountingDown) {
            offer.countDown()
            currentOnPlay()
        }
    }
}

/** Closes the player when it is at the end and nothing follows, also in the background. */
@Composable
fun CloseAtEndEffect(
    offer: UpNextOffer,
    hasEnded: () -> Boolean,
    isNextKnown: () -> Boolean,
    hasNext: () -> Boolean,
) {
    val isDone by rememberUpdatedState { hasEnded() && isNextKnown() && offer.closesAtEnd(hasNext()) }
    LaunchedEffect(offer) {
        snapshotFlow { isDone() }.first { it }
        playerMediaLinkId.value = null
    }
}

/** Shows [offer] above the small player, the large one has the [UpNextScreen]. */
@Composable
fun NextEpisodePrompt(
    offer: UpNextOffer,
    next: PlayNext,
    onPlay: () -> Unit,
) {
    if (!offer.isVisible) return
    Div({
        classes("as-player-next")
        attr("role", "region")
        attr("aria-label", "Next ${next.kind}")
    }) {
        val secondsLeft = offer.secondsLeft
        val heading = when {
            offer.isAsking -> STILL_WATCHING
            secondsLeft == null -> "Next ${next.kind}"
            else -> "Next ${next.kind} in ${count(secondsLeft, "second")}"
        }
        Div({
            classes("as-player-next-label")
            // Screen readers would read every second.
            attr("aria-hidden", "true")
        }) { Text(heading) }
        Div({
            classes("as-player-next-title")
            title(next.title)
            attr("aria-hidden", "true")
        }) { Text(next.title) }
        Div({
            classes("visually-hidden")
            attr("role", "status")
        }) {
            Text(if (secondsLeft == null) "$heading: ${next.title}" else "${next.title} starts in $NEXT_EPISODE_COUNTDOWN seconds")
        }
        Div({ classes("as-player-next-actions") }) {
            Button({
                classes("as-btn-primary")
                attr("type", "button")
                onClick { onPlay() }
            }) { Text(if (offer.isAsking) "Continue" else "Play now") }
            Button({
                classes("as-btn-secondary")
                attr("type", "button")
                onClick { offer.dismiss() }
            }) { Text("Dismiss") }
        }
    }
}

/** Keeps its place without an [episode], so the other controls don't move. */
@Composable
fun EpisodeSkipButton(
    episode: PlayNext?,
    isNext: Boolean,
    onPlay: (PlayNext) -> Unit,
) {
    Button({
        classes("as-player-button", "is-episode")
        attr("type", "button")
        // Like the other buttons of the player.
        onMouseDown { it.preventDefault() }
        if (episode == null) {
            classes("invisible")
            disabled()
        } else {
            val label = "${if (isNext) "Next" else "Previous"} ${episode.kind}: ${episode.title}"
            attr("data-tooltip", "$label (${if (isNext) "N" else "P"})")
            attr("aria-label", label)
            onClick { onPlay(episode) }
        }
    }) { BiIcon(if (isNext) "bi-skip-end-fill" else "bi-skip-start-fill") }
}
