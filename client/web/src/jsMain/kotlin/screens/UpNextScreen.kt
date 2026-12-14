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
import anystream.components.MediaShelf
import anystream.components.PosterImage
import anystream.components.WatchedOverlay
import anystream.components.timeLeft
import anystream.components.wideImages
import anystream.presentation.media.MediaCardModel
import anystream.presentation.player.NEXT_EPISODE_COUNTDOWN
import anystream.presentation.player.PlayNext
import anystream.presentation.player.STILL_WATCHING
import org.jetbrains.compose.web.dom.*

/**
 * What to watch after the credits have started, around the picture, which is small then.
 *
 * @param next starts by itself at the end when [startsNext].
 * @param isAsking nothing starts then until the user wants it.
 * @param cards with [next] as the first one.
 */
@Composable
internal fun UpNextScreen(
    next: PlayNext?,
    cards: List<MediaCardModel>,
    secondsLeft: Int?,
    startsNext: Boolean,
    isAsking: Boolean,
    onPlayNext: () -> Unit,
    onPlay: (MediaCardModel) -> Unit,
    onClose: () -> Unit,
) {
    Div({
        classes("as-up-next")
        attr("role", "region")
        attr("aria-label", "Up next")
    }) {
        Div({ classes("as-up-next-details") }) {
            H1 { Text(if (isAsking) STILL_WATCHING else "Up next") }
            if (next != null) {
                val title = listOfNotNull(next.card?.title.takeIf { next.kind == "episode" }, next.title).joinToString(" · ")
                Div({ classes("as-up-next-title") }) { Text(title) }
                if (isAsking) {
                    Div({
                        classes("visually-hidden")
                        attr("role", "status")
                    }) { Text(STILL_WATCHING) }
                } else if (startsNext) {
                    Div({
                        // Screen readers would read every second.
                        attr("aria-hidden", "true")
                    }) { Text(if (secondsLeft == null) "Starts at the end" else "Starts in $secondsLeft s") }
                    Div({
                        classes("visually-hidden")
                        attr("role", "status")
                    }) { Text("$title starts ${if (secondsLeft == null) "at the end" else "in $NEXT_EPISODE_COUNTDOWN seconds"}") }
                }
                Button({
                    classes("btn", "btn-primary")
                    attr("type", "button")
                    onClick { onPlayNext() }
                }) { Text(if (isAsking) "Continue" else "Play now") }
            }
        }
        Button({
            classes("as-player-button", "as-up-next-close")
            attr("type", "button")
            attr("title", "Close player")
            attr("aria-label", "Close player")
            onClick { onClose() }
        }) { I({ classes("bi", "bi-x-lg") }) }
        MediaShelf("Continue watching", cards, key = { it.metadataId.value }) { card -> UpNextCard(card) { onPlay(card) } }
    }
}

/** Unlike other cards it plays at once, its details would be behind the player. */
@Composable
private fun UpNextCard(
    card: MediaCardModel,
    onPlay: () -> Unit,
) {
    val details = listOfNotNull(card.subtitle, card.timeLeft)
    Button({
        classes("as-poster-card", "as-poster-wide", "as-up-next-card")
        attr("type", "button")
        attr("aria-label", "Play ${(listOf(card.title) + details).joinToString()}")
        onClick { onPlay() }
    }) {
        Div({ classes("as-poster") }) {
            PosterImage(card.wideImages, card.title, 480)
            WatchedOverlay(card.state)
        }
        Div({ classes("as-poster-caption") }) {
            Div({ classes("as-poster-title") }) { Text(card.title) }
            details.forEach { Div({ classes("as-poster-subtitle") }) { Text(it) } }
        }
    }
}
