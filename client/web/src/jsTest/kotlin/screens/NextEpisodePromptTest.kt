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

import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.UpNext
import anystream.presentation.player.NextEpisodeOffer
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
    private val episode = UpNext(
        episode = Episode(
            id = MetadataId("next"),
            showId = MetadataId("show"),
            seasonId = MetadataId("season"),
            name = "The Second One",
            tmdbId = 2,
            overview = "",
            airDate = null,
            number = 2,
            seasonNumber = 1,
            tmdbRating = null,
        ),
        mediaLinkId = MediaLinkId("next"),
    )

    private fun HTMLElement.buttons() = querySelectorAll("button").asList().map { it as HTMLButtonElement }

    @Test
    fun offersTheNextEpisode() =
        GlobalScope.promise {
            val offer = NextEpisodeOffer().apply { update(40.minutes, 40.minutes, hasEnded = true) }
            var starts = 0
            val root = document.createElement("div") as HTMLElement
            val composition = renderComposable(root) {
                NextEpisodePrompt(offer, episode, canCountDown = true, isInMiniMode = false) { starts += 1 }
            }
            delay(100.milliseconds)
            assertTrue("Next episode in 10 s" in root.textContent.orEmpty())
            assertTrue("S1 E2 · The Second One" in root.textContent.orEmpty())
            root.buttons().first { it.textContent == "Play now" }.click()
            assertEquals(1, starts)

            root.buttons().first { it.textContent == "Dismiss" }.click()
            delay(100.milliseconds)
            assertEquals("", root.textContent)
            assertEquals(null, offer.secondsLeft)
            composition.dispose()
        }

    @Test
    fun skipsOnlyToExistingEpisodes() =
        GlobalScope.promise {
            var played: UpNext? = null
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
