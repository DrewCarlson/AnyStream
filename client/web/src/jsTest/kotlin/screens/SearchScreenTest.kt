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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.MetadataId
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.api.SearchResponse
import anystream.settle
import anystream.util.RecentSearches
import anystream.waitUntil
import app.softwork.routingcompose.Path
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** Changes the address of the browser like the real one. */
private class AddressRouter : Router {
    var address by mutableStateOf("/search")
        private set

    init {
        window.history.replaceState(null, "", address)
    }

    override val currentPath get() = Path(address.substringBefore('?'), null)

    override fun navigate(
        to: String,
        hide: Boolean,
        replace: Boolean,
    ) {
        window.history.replaceState(null, "", to)
        address = to
    }

    @Composable
    override fun getPath(initPath: String): State<String> = rememberUpdatedState(address)
}

class SearchScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val address = window.location.href
    private val server = FakeServer()
    private val router = FakeRouter()
    private val user = UserId("user")
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        RecentSearches(user).clear()
        window.history.replaceState(null, "", address)
    }

    private fun search(
        query: String,
        vararg shows: String,
    ) {
        val results = shows.map { name ->
            val show = TvShow(MetadataId(name), name, 1, "", firstAirDate = null, createdAt = Instant.fromEpochSeconds(0))
            SearchResponse.TvShowResult(show, 1)
        }
        server.bodies["/api/search"] = json.encodeToString(SearchResponse(tvShows = results))
        window.history.replaceState(null, "", "/search?q=$query")
        composition = renderComposable(root) { FakeApp(server.client, router) { SearchScreen() } }
    }

    @Test
    fun aSearchThatFoundSomethingIsOfferedAgain() =
        runTest {
            search("show", "The show", "Show")
            waitUntil { root.all("a.as-search-top").isNotEmpty() }
            assertEquals(emptyList(), RecentSearches(user).queries)
            val best = root.all("a.as-search-top").single()
            assertEquals("/media/Show", best.getAttribute("href"))
            best.click()
            assertEquals(listOf("/media/Show"), router.opened)
            assertEquals(listOf("show"), RecentSearches(user).queries)

            root.all("[aria-label='Clear search']").single().click()
            waitUntil { root.all("[aria-label='Recent searches'] button").isNotEmpty() }
            root.all("[aria-label='Recent searches'] button").single().click()
            waitUntil { root.all("a.as-search-top").isNotEmpty() }
            assertEquals("show", (root.all("input").single() as HTMLInputElement).value)
        }

    @Test
    fun searchInTheMenuStartsAgain() =
        runTest {
            val router = AddressRouter()
            server.bodies["/api/search"] = json.encodeToString(SearchResponse())
            composition = renderComposable(root) { FakeApp(server.client, router) { SearchScreen() } }

            fun input() = root.all("input").single() as HTMLInputElement
            settle()
            input().value = "show"
            input().dispatchEvent(Event("input", EventInit(bubbles = true)))
            waitUntil { router.address == "/search?q=show" }
            assertEquals("/search?q=show", router.address)
            router.navigate("/search")
            waitUntil { input().value.isEmpty() }
            assertEquals("", input().value)
        }

    @Test
    fun theOnlyTitleIsNotShownTwice() =
        runTest {
            search("show", "Show")
            waitUntil { root.all(".as-poster-card").size == 1 }
            assertEquals(1, root.all("a.as-poster-title").size)
            assertEquals(emptyList(), root.all("a.as-search-top"))
        }

    @Test
    fun recentSearchesAreKeptForEachUserOnce() {
        val searches = RecentSearches(user)
        (1..9).forEach { searches.add("title $it") }
        searches.add("Title 5")
        assertEquals(listOf("Title 5", "title 9", "title 8", "title 7", "title 6", "title 4", "title 3", "title 2"), searches.queries)
        assertEquals(searches.queries, RecentSearches(user).queries)
        assertEquals(emptyList(), RecentSearches(UserId("other")).queries)
    }
}
