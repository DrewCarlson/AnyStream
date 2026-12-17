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
import anystream.models.MediaLinkId
import anystream.presentation.player.PlayNext
import anystream.presentation.player.STILL_WATCHING
import anystream.presentation.player.UpNextOffer
import kotlinx.browser.document
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.promise
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(DelicateCoroutinesApi::class)
class NextEpisodePromptTest {
    private val episode = PlayNext(MediaLinkId("next"), "S1 E2 · The Second One")

    private fun HTMLElement.buttons() = querySelectorAll("button").asList().map { it as HTMLButtonElement }

    private fun checkPrompt(content: @Composable (UpNextOffer, onPlay: () -> Unit) -> Unit) =
        GlobalScope.promise {
            val offer = UpNextOffer().apply { update(40.minutes, 40.minutes, hasEnded = true) }
            var starts = 0
            val root = document.createElement("div") as HTMLElement
            val composition = renderComposable(root) {
                CountDownEffect(offer, canCountDown = true) { starts += 1 }
                content(offer) { starts += 1 }
            }
            delay(100.milliseconds)
            assertTrue("in 10 seconds" in root.textContent.orEmpty())
            assertTrue("S1 E2 · The Second One" in root.textContent.orEmpty())
            root.buttons().first { it.textContent == "Play now" }.click()
            assertEquals(1, starts)

            offer.ask()
            delay(100.milliseconds)
            assertEquals(null, offer.secondsLeft)
            assertTrue(STILL_WATCHING in root.textContent.orEmpty())
            root.buttons().first { it.textContent == "Continue" }.click()
            assertEquals(2, starts)
            offer.dismiss()
            delay(100.milliseconds)
            assertEquals(null, offer.secondsLeft)
            composition.dispose()
        }

    @Test
    fun offersTheNextEpisodeInTheSmallPlayer() = checkPrompt { offer, onPlay -> NextEpisodePrompt(offer, episode, onPlay) }

    @Test
    fun offersTheNextEpisodeInTheLargePlayer() =
        checkPrompt { offer, onPlay ->
            UpNextScreen(
                next = episode,
                cards = emptyList(),
                secondsLeft = offer.secondsLeft,
                startsNext = true,
                isAsking = offer.isAsking,
                onPlayNext = onPlay,
                onPlay = {},
                onClose = {},
            )
        }

    @Test
    fun skipsOnlyToExistingEpisodes() =
        GlobalScope.promise {
            var played: PlayNext? = null
            val root = document.createElement("div") as HTMLElement
            val composition = renderComposable(root) {
                EpisodeSkipButton(null, isNext = false) { played = it }
                EpisodeSkipButton(episode, isNext = true) { played = it }
            }
            val (previous, next) = root.buttons()
            assertTrue(previous.disabled)
            assertEquals("Next episode: S1 E2 · The Second One", next.getAttribute("aria-label"))
            next.click()
            assertEquals(episode, played)
            composition.dispose()
        }
}
