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
package anystream.components

import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.Episode
import anystream.models.MetadataId
import anystream.models.TvShow
import anystream.models.api.SearchResponse
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.EventTarget
import org.w3c.dom.events.FocusEvent
import org.w3c.dom.events.FocusEventInit
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class SearchBarTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val outside = document.createElement("button").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()

    @AfterTest
    fun cleanUp() {
        root.remove()
        outside.remove()
    }

    private val input get() = root.querySelector(".as-topbar-search-input") as HTMLInputElement
    private val dropdown get() = root.querySelector(".as-search-dropdown")
    private val rows get() = root.all(".as-search-row")

    /** Only an episode matches. */
    private suspend fun search(text: String) {
        val show = TvShow(MetadataId("show"), "The Show", 1, "", firstAirDate = null, createdAt = Instant.fromEpochSeconds(0))
        val episode =
            Episode(MetadataId("episode"), show.id, MetadataId("s2"), "Pilot & more", 1, "", airDate = null, 3, 2, tmdbRating = null)
        server.bodies["/api/search"] = json.encodeToString(SearchResponse(episodes = listOf(SearchResponse.EpisodeResult(episode, show))))
        type(text)
        waitUntil { root.querySelector(".as-search-see-all") != null }
    }

    private suspend fun type(text: String) {
        renderComposable(root) { FakeApp(server.client, router) { Navbar() } }
        settle()
        input.focus()
        input.value = text
        input.dispatchEvent(Event("input", EventInit(bubbles = true)))
    }

    /** The browser of the tests may not send it, as its window has no focus. */
    private fun leave(
        element: EventTarget,
        next: EventTarget?,
    ) {
        element.dispatchEvent(FocusEvent("focusout", FocusEventInit(relatedTarget = next, bubbles = true)))
    }

    @Test
    fun listsEpisodes() =
        runTest {
            search("pilot")
            val row = rows.single()
            assertEquals("/media/episode", row.getAttribute("href"))
            assertEquals("Pilot & more", row.querySelector(".as-search-row-title")!!.textContent)
            assertEquals("Episode·The Show · S2 E3", row.querySelector(".as-search-row-meta")!!.textContent)
        }

    @Test
    fun retryingKeepsTheFocusInTheSearch() =
        runTest {
            type("pilot")
            waitUntil { dropdown?.querySelector("button") != null }
            val retry = dropdown!!.querySelector("button") as HTMLElement
            retry.focus()
            retry.click()
            settle()
            assertEquals<Any?>(input, document.activeElement)
            assertNotNull(dropdown)
        }

    @Test
    fun escapeOnAResultReturnsToTheInput() =
        runTest {
            search("pilot")
            rows.first().focus()
            settle()
            assertNotNull(dropdown)
            document.activeElement!!.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "Escape", bubbles = true)))
            settle()
            assertNull(dropdown)
            assertEquals("", input.value)
            assertEquals<Any?>(input, document.activeElement)
        }

    @Test
    fun closesWhenTheFocusLeaves() =
        runTest {
            search("pilot")
            leave(input, rows.first())
            settle()
            assertNotNull(dropdown)
            // A click on something without focus, or another window.
            leave(rows.first(), null)
            settle()
            assertNotNull(dropdown)
            leave(rows.first(), outside)
            settle()
            assertNull(dropdown)
            assertEquals("pilot", input.value)
        }

    @Test
    fun allResultsAreALink() =
        runTest {
            search(" pilot & more ")
            val link = root.querySelector(".as-search-see-all") as HTMLElement
            assertEquals("/search?q=pilot%20%26%20more", link.getAttribute("href"))
            link.click()
            settle()
            assertEquals(listOf("/search?q=pilot%20%26%20more"), router.opened)
            assertNull(dropdown)
            assertEquals("", input.value)
        }
}
