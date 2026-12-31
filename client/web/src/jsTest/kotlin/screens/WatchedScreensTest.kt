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
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.media.PersonImage
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.TagId
import anystream.models.TvShow
import anystream.models.UserMediaState
import anystream.models.api.CurrentlyWatching
import anystream.models.api.HomeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.PersonResponse
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.SearchResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.TvShowsResponse
import anystream.models.api.WatchlistItem
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.home.HomeScreenProps
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/** A show without files stays unwatched on the server, so loading it again brings the same response. */
class WatchedScreensTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val address = window.location.href
    private val server = FakeServer()
    private val show = TvShow(MetadataId("show"), "Show", 1, "", firstAirDate = null, createdAt = Instant.fromEpochSeconds(0))
    private val states = mapOf(show.id to UserMediaState())

    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        window.history.replaceState(null, "", address)
    }

    private fun isWatched() = root.querySelector(".as-poster-badge.watched") != null

    /** One of the buttons at the top of a title. */
    private fun action(name: String) =
        root.all(".as-media-actions > button").firstOrNull { name in it.getAttribute("aria-label").orEmpty() }

    /** Marks the show as watched on its card and lets the screen load [path] again. */
    private fun checkCard(
        path: String,
        body: String,
        canReload: Boolean = true,
        screen: @Composable () -> Unit,
    ): TestResult =
        runTest {
            server.bodies[path] = body
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { screen() } }
            waitUntil { root.all(".as-poster-menu").isNotEmpty() }
            settle()
            root.all(".as-poster-menu").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            assertFalse(isWatched())

            if (!canReload) server.bodies.remove(path)
            server.requests.clear()
            val answer = CompletableDeferred<Unit>()
            server.beforeChange = answer::await
            root.all("[role=menuitem]").first { it.textContent == "Mark as watched" }.click()
            waitUntil { isWatched() }
            assertTrue(isWatched())
            answer.complete(Unit)
            waitUntil { "GET $path" in server.requests }
            assertEquals(listOf("PUT /api/media/show/watched", "GET $path"), server.requests.take(2))
            settle()
            assertEquals(!canReload, isWatched())
        }

    private fun checkHome(canReload: Boolean): TestResult {
        val home = HomeResponse(
            currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
            recentlyAdded = RecentlyAdded(emptyMap(), listOf(show)),
            popular = Popular(emptyMap(), emptyList()),
            userStates = states,
        )
        server.bodies["/api/library"] = "[]"
        val presenter = HomeScreenPresenter(server.client)
        val props = HomeScreenProps(WatchedChanges(server.client, MainScope()))
        return checkCard("/api/home", json.encodeToString(home), canReload) { HomeScreen(presenter.model(props)) }
    }

    @Test
    fun homeShowsWhatTheServerKnows() = checkHome(canReload = true)

    @Test
    fun aChangeOnHomeStaysWhenItCannotBeLoadedAgain() = checkHome(canReload = false)

    @Test
    fun aPersonShowsWhatTheServerKnows(): TestResult {
        val id = TagId("person")
        val person = PersonResponse(Person(id, "Person", null), tvShows = listOf(show), userStates = states)
        return checkCard("/api/people/person", json.encodeToString(person)) { PersonScreen(id) }
    }

    @Test
    fun aPersonWithoutPictureHasInitials() =
        runTest {
            fun images() = root.all(".as-media-person-image img").size
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { PersonImage(Person(TagId("a"), "Ann Bell", null, hasPicture = false)) }
            }
            assertEquals("AB", root.textContent)
            assertEquals(0, images())
            composition?.dispose()
            // Older servers don't tell.
            composition =
                renderComposable(root) { FakeApp(server.client, FakeRouter()) { PersonImage(Person(TagId("a"), "Ann Bell", null)) } }
            assertEquals(1, images())
        }

    @Test
    fun theSearchShowsWhatTheServerKnows(): TestResult {
        window.history.replaceState(null, "", "/search?q=show")
        val results = SearchResponse(tvShows = listOf(SearchResponse.TvShowResult(show, 1)), userStates = states)
        return checkCard("/api/search", json.encodeToString(results)) { SearchScreen() }
    }

    private fun checkLibrary(canReload: Boolean): TestResult {
        // The screen remembers the titles of the last library.
        val library = Library(LibraryId("tv-$canReload"), MediaKind.TV, "TV")
        server.bodies["/api/library"] = json.encodeToString(listOf(library))
        val shows = TvShowsResponse(listOf(show), emptyList(), total = 1, userStates = states)
        return checkCard("/api/library/${library.id}", json.encodeToString(shows), canReload) { LibraryScreen(library.id) }
    }

    @Test
    fun aLibraryShowsWhatTheServerKnows() = checkLibrary(canReload = true)

    @Test
    fun aChangeInALibraryStaysWhenItCannotBeLoadedAgain() = checkLibrary(canReload = false)

    @Test
    fun aTitleIsRemovedFromTheWatchlistOnHome() =
        runTest {
            val home = HomeResponse(
                currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
                recentlyAdded = RecentlyAdded(emptyMap(), listOf(show)),
                popular = Popular(emptyMap(), emptyList()),
                userStates = states,
                watchlist = listOf(WatchlistItem(tvShow = show)),
            )
            server.bodies["/api/library"] = "[]"
            server.bodies["/api/home"] = json.encodeToString(home)
            val presenter = HomeScreenPresenter(server.client)
            val props = HomeScreenProps(WatchedChanges(server.client, MainScope()))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { HomeScreen(presenter.model(props)) } }
            waitUntil { root.all(".as-poster-menu").size == 2 }
            settle()

            suspend fun remove() {
                root.all(".as-poster-menu").last().click()
                waitUntil { root.all("[role=menuitem]").isNotEmpty() }
                root.all("[role=menuitem]").first { it.textContent == "Remove from watchlist" }.click()
            }
            server.beforeChange = { error("offline") }
            remove()
            waitUntil { "Couldn't remove it from your watchlist" in root.textContent!! }
            assertTrue("Couldn't remove it from your watchlist" in root.textContent!!)
            assertEquals(2, root.all(".as-poster-menu").size)

            server.beforeChange = {}
            server.bodies.remove("/api/home")
            remove()
            waitUntil { root.all(".as-poster-menu").size == 1 }
            assertEquals(1, root.all(".as-poster-menu").size)
            assertTrue("DELETE /api/watchlist/show" in server.requests)
        }

    @Test
    fun aTitleIsAddedToTheWatchlist() =
        runTest {
            fun answer(isListed: Boolean) {
                server.bodies["/api/media/show"] =
                    json.encodeToString<MediaLookupResponse>(TvShowResponse(show, emptyList(), inWatchlist = isListed))
            }
            answer(false)
            val presenter = MediaScreenPresenter(server.client)
            val props = MediaScreenProps(show.id, WatchedChanges(server.client, MainScope()))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { MediaScreen(presenter.model(props)) } }

            fun label() = action("watchlist")?.getAttribute("aria-label")
            waitUntil { label() != null }
            assertEquals("Add to watchlist", label())
            answer(true)
            action("watchlist")!!.click()
            waitUntil { label() == "Remove from watchlist" }
            settle()
            assertEquals("Remove from watchlist", label())
            assertTrue("PUT /api/watchlist/show" in server.requests)
        }

    @Test
    fun detailsShowWhatTheServerKnows() =
        runTest {
            val response = json.encodeToString<MediaLookupResponse>(TvShowResponse(show, emptyList(), userStates = states))
            server.bodies["/api/media/show"] = response
            val presenter = MediaScreenPresenter(server.client)
            val props = MediaScreenProps(show.id, WatchedChanges(server.client, MainScope()))
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { MediaScreen(presenter.model(props)) }
            }
            settle()

            fun button() = action("watched")!!

            fun label() = button().getAttribute("aria-label")
            assertEquals("Mark as watched", label())
            server.bodies.clear()
            button().click()
            settle()
            assertEquals("Mark as unwatched", label())

            server.bodies["/api/media/show"] = response
            button().click()
            settle()
            button().click()
            settle()
            assertEquals("Mark as watched", label())
        }

    @Test
    fun detailsAskHowToMarkWhatWasStarted() =
        runTest {
            val started = mapOf(show.id to UserMediaState(unwatchedCount = 2, isPartlyWatched = true))
            server.bodies["/api/media/show"] =
                json.encodeToString<MediaLookupResponse>(TvShowResponse(show, emptyList(), userStates = started))
            val presenter = MediaScreenPresenter(server.client)
            val props = MediaScreenProps(show.id, WatchedChanges(server.client, MainScope()))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { MediaScreen(presenter.model(props)) } }
            waitUntil { action("watched") != null }
            action("watched")!!.click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            assertEquals(listOf<String?>("Mark as watched", "Mark as unwatched"), root.all("[role=menuitem]").map { it.textContent })
            root.all("[role=menuitem]").last().click()
            waitUntil { "DELETE /api/media/show/watched" in server.requests }
            assertTrue("DELETE /api/media/show/watched" in server.requests)
        }

    @Test
    fun detailsCanBeSharedAndOpenedInTheApp() =
        runTest {
            server.bodies["/api/media/show"] =
                json.encodeToString<MediaLookupResponse>(TvShowResponse(show, emptyList(), userStates = states))
            val navigator = window.navigator.asDynamic()
            val shared = mutableListOf<String>()
            val share = { data: dynamic ->
                shared += "${data.title} ${data.url}"
                kotlin.js.Promise.resolve(Unit)
            }
            val property = js("({ configurable: true })")
            property.value = share
            js("Object").defineProperty(navigator, "share", property)
            val matchMedia = window.asDynamic().matchMedia
            window.asDynamic().matchMedia = { _: String -> js("({ matches: true })") }
            val presenter = MediaScreenPresenter(server.client)
            val props = MediaScreenProps(show.id, WatchedChanges(server.client, MainScope()))
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { MediaScreen(presenter.model(props)) }
            }
            settle()

            suspend fun entry(label: String): HTMLElement {
                action("More")!!.click()
                waitUntil { root.all("[role=menuitem]").isNotEmpty() }
                return root.all("[role=menuitem]").single { it.textContent == label }
            }
            entry("Share").click()
            settle()
            assertEquals(listOf("${show.name} https://test.invalid/media/show"), shared)
            val link = entry("Open in the app")
            assertEquals("anystream://open/media/show", link.getAttribute("href")!!.substringBefore('?'))
            js("Reflect").deleteProperty(navigator, "share")
            window.asDynamic().matchMedia = matchMedia
        }
}
