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
import anystream.FakeApp
import anystream.FakeServer
import anystream.PathRouter
import anystream.all
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.api.WatchlistItem
import anystream.models.api.WatchlistResponse
import anystream.playerMediaLinkId
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class ListPagesTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = PathRouter("/")
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        playerMediaLinkId.value = null
        composition?.dispose()
        root.remove()
    }

    private fun show(content: @Composable () -> Unit) {
        composition = renderComposable(root) { FakeApp(server.client, router) { content() } }
    }

    private val text get() = root.textContent.orEmpty()

    private fun movie(id: String) =
        Movie(
            id = MetadataId(id),
            title = "Movie $id",
            overview = "",
            tmdbId = 1,
            imdbId = null,
            runtime = 2.hours,
            releaseDate = null,
            createdAt = Instant.fromEpochSeconds(0),
            contentRating = null,
        )

    private fun answer(vararg ids: String) {
        val items = ids.map { WatchlistItem(movie = movie(it), mediaLinkId = MediaLinkId("file-$it")) }
        server.bodies["/api/watchlist"] = json.encodeToString(WatchlistResponse(items))
    }

    @Test
    fun titlesAreRemovedFromTheWatchlist() =
        runTest {
            answer("1", "2")
            show { WatchlistScreen() }
            waitUntil { "Movie 2" in text }
            assertContains(text, "Movie 1")
            assertContains(text, "2 titles")

            answer("2")
            root.all("[aria-label='More options for Movie 1']").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            root.all("[role=menuitem]").single { it.textContent == "Remove from watchlist" }.click()
            waitUntil { "Movie 1" !in text }
            assertTrue("Movie 1" !in text)
            waitUntil { "DELETE /api/watchlist/1" in server.requests }
            assertContains(server.requests, "DELETE /api/watchlist/1")
        }

    @Test
    fun anEmptyWatchlistTellsHowToFillIt() =
        runTest {
            answer()
            show { WatchlistScreen() }
            waitUntil { "Your watchlist is empty" in text }
            assertContains(text, "Your watchlist is empty")
            root.all("button").single { it.textContent == "Go to home" }.click()
            assertEquals(listOf("/home"), router.opened)
        }

    @Test
    fun aWatchlistThatFailedIsLoadedAgain() =
        runTest {
            show { WatchlistScreen() }
            waitUntil { "Couldn't load your watchlist" in text }
            assertContains(text, "Couldn't load your watchlist")
            answer("1")
            root.all("button").single { it.textContent == "Try again" }.click()
            waitUntil { "Movie 1" in text }
            assertContains(text, "Movie 1")
        }

    private val links get() = root.all("a").map { it.textContent to it.getAttribute("href") }

    @Test
    fun allLibrariesAndListsAreOnOnePage() =
        runTest {
            server.session.writePermissions(setOf(Permission.ViewCollection))
            server.bodies["/api/library"] = json.encodeToString(listOf(Library(LibraryId("tv"), MediaKind.TV, "Series")))
            server.client.library.getLibraries()
            show { LibrariesPage() }
            waitUntil { links.size == 4 }
            assertEquals(
                listOf("Series" to "/library/tv", "Watchlist" to "/watchlist", "Playlists" to "/playlists", "History" to "/history"),
                links,
            )
        }

    @Test
    fun whoMayNotSeeTitlesOnlyHasAHistory() =
        runTest {
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            show { LibrariesPage() }
            waitUntil { links.isNotEmpty() }
            assertEquals(listOf("History" to "/history"), links)
        }
}
