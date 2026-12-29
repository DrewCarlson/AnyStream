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

import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.LibraryControls
import anystream.components.media.RatingDialog
import anystream.components.media.UserRatings
import anystream.models.AverageRating
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.LibraryFilters
import anystream.models.LibraryQuery
import anystream.models.MediaCollection
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.PersonalRating
import anystream.models.UserListId
import anystream.models.VideoResolution
import anystream.models.api.CollectionItem
import anystream.models.api.CollectionResponse
import anystream.models.api.Playlist
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import anystream.playerMediaLinkId
import anystream.playerPlaylist
import anystream.presentation.collection.CollectionScreenPresenter
import anystream.presentation.collection.CollectionScreenProps
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.media.WatchedChanges
import anystream.routing.Routes
import anystream.routing.WebRouter
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class CollectionScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        playerMediaLinkId.value = null
        playerPlaylist.value = null
    }

    private fun movie(name: String) =
        Movie(
            id = MetadataId(name),
            title = name,
            overview = "",
            tmdbId = 1,
            imdbId = null,
            runtime = 90.minutes,
            releaseDate = null,
            createdAt = Instant.fromEpochSeconds(0),
            contentRating = null,
        )

    private fun titles() = root.all("a.as-poster-title").map { it.textContent }

    @Test
    fun titlesAreOrderedAndPlayedAsAPlaylist() =
        runTest {
            fun collectionIs(vararg names: String) {
                server.bodies["/api/collections/best"] = json.encodeToString(
                    CollectionResponse(
                        MediaCollection(CollectionId("best"), "Best", CollectionType.CUSTOM, "About it"),
                        names.map { CollectionItem(movie(it), mediaLinkId = MediaLinkId("file-$it")) },
                        total = names.size,
                    ),
                )
            }
            collectionIs("A", "B", "C")
            server.session.writePermissions(setOf(Permission.ManageCollection))
            val list = UserListId("best")
            server.bodies["/api/playlists/best"] = json.encodeToString(
                PlaylistResponse(
                    playlist = Playlist(list, "Best", 1),
                    items = listOf(PlaylistItem(MetadataId("A"), "A", mediaLinkId = MediaLinkId("file-A"))),
                ),
            )
            val router = WebRouter(FakeRouter())
            val presenter = CollectionScreenPresenter(server.client)
            val props = CollectionScreenProps(
                collectionId = CollectionId("best"),
                changes = WatchedChanges(server.client, MainScope()),
                onPlay = { file, listId -> router.pushRoute(Routes.Player(file, listId)) },
            )
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { CollectionScreen(presenter.model(props)) } }
            waitUntil { titles().size == 3 }
            settle()

            collectionIs("A", "C", "B")
            root.all("[aria-label='More options for C']").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            root.all("[role=menuitem]").first { it.textContent == "Move up" }.click()
            waitUntil { titles() == listOf("A", "C", "B") }
            settle()
            assertEquals(listOf("A", "C", "B"), titles())
            assertEquals("More options for C", document.activeElement?.getAttribute("aria-label"))
            assertEquals(listOf("""{"before":"B"}"""), server.changes)

            root.all("button").first { it.textContent == "Play all" }.click()
            waitUntil { playerMediaLinkId.value != null }
            assertEquals(MediaLinkId("file-A"), playerMediaLinkId.value)
            assertEquals(list, playerPlaylist.value?.playlistId)
        }

    @Test
    fun everyCollectionIsOneLinkForTheKeyboard() =
        runTest {
            val collections = listOf(
                MediaCollection(CollectionId("a"), "Trilogy", CollectionType.AUTOMATIC, size = 3, posterIds = listOf(MetadataId("m"))),
                MediaCollection(CollectionId("b"), "New", CollectionType.SMART),
            )
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { CollectionsScreen(CollectionsScreenModel.Loaded(collections)) }
            }
            waitUntil { root.all("a").isNotEmpty() }
            val links = root.all("a:not([tabindex='-1'])")
            assertEquals(listOf("Trilogy, 3 titles", "New, Smart collection"), links.map { it.getAttribute("aria-label") })
            assertEquals(listOf("/collections/a", "/collections/b"), links.map { it.getAttribute("href") })
            assertEquals(emptyList(), root.all("button").filter { it.textContent == "New collection" })
        }

    @Test
    fun aRatingIsChosenOnce() =
        runTest {
            val ratings = mutableListOf<Int?>()
            var isOpen by mutableStateOf(true)
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    if (isOpen) RatingDialog("Film", PersonalRating(7), onRate = { ratings += it }, onClose = { isOpen = false })
                }
            }
            waitUntil { root.all("dialog").isNotEmpty() }
            assertEquals("3.5 of 5 stars", root.all("[aria-pressed=true]").single().getAttribute("aria-label"))
            assertEquals(10, root.all(".as-rating-stars button").size)
            assertEquals(1, root.all(".bi-star-half").size)
            root.all("[aria-label='3.5 of 5 stars']").single().click()
            waitUntil { root.all("dialog").isEmpty() }
            assertEquals(emptyList(), ratings)
            isOpen = true
            waitUntil { root.all("dialog").isNotEmpty() }
            root.all("button").first { it.textContent == "Remove rating" }.click()
            assertEquals(listOf<Int?>(null), ratings)
        }

    @Test
    fun theArrowKeysChangeARatingByHalfAStar() =
        runTest {
            val ratings = mutableListOf<Int?>()
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { RatingDialog("Film", PersonalRating(7), onRate = { ratings += it }, onClose = {}) }
            }
            waitUntil { root.all("dialog").isNotEmpty() }
            val current = root.all("[aria-pressed=true]").single() as HTMLElement
            current.focus()
            current.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "ArrowRight", bubbles = true)))
            waitUntil { root.all(".as-rating-stars .bi-star-fill").size == 4 }
            assertEquals("4 of 5 stars", document.activeElement?.getAttribute("aria-label"))
            assertEquals(emptyList(), ratings)
            (document.activeElement as HTMLElement).click()
            assertEquals(listOf<Int?>(8), ratings)
        }

    @Test
    fun theAverageOfAllUsersIsShownWithTheOwnRating() =
        runTest {
            var clicks = 0
            var average by mutableStateOf<AverageRating?>(AverageRating(8.4, 3))
            var own by mutableStateOf<Int?>(7)
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { UserRatings(average, own, onRate = { clicks++ }) }
            }
            val button = root.all("button").single()
            assertEquals(
                "Average rating 4.2 of 5 stars, 3 ratings. Your rating 3.5 of 5 stars. Rate",
                button.getAttribute("aria-label"),
            )
            assertEquals("4.23 ratingsYour rating3.5", button.textContent)
            button.click()
            assertEquals(1, clicks)
            own = null
            waitUntil { root.all("button").single().textContent == "4.23 ratingsRate" }
            average = null
            waitUntil { root.all("button").isEmpty() }
        }

    @Test
    fun newFiltersAreOnlyOfferedByServersThatKnowThem() =
        runTest {
            val filters = LibraryFilters(
                minRatings = listOf(80),
                resolutions = listOf(VideoResolution.UHD),
                addedWithin = listOf(7),
                hasCollections = true,
                hasHdr = true,
                audioLanguages = listOf("deu"),
                hasMoreFilters = true,
            )
            var shown by mutableStateOf(filters)
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { LibraryControls(MediaKind.TV, LibraryQuery(), shown) {} }
            }
            root.all("[aria-haspopup=dialog]").single().click()
            waitUntil { root.all("dialog").isNotEmpty() }

            fun offered() = root.all(".as-library-controls option, dialog .as-chip").map { it.textContent.orEmpty() }.toSet()
            val new = offered()
            shown = LibraryFilters()
            settle()
            assertEquals(
                setOf("My rating", "Last watched", "Newest episode", "Started", "80% or better", "4K", "HDR", "German", "Last week"),
                new - offered(),
            )
        }

    @Test
    fun anEmptyListOffersToCreateTheFirstCollection() =
        runTest {
            var created: String? = null
            val model = CollectionsScreenModel.Loaded(emptyList(), onCreate = { name, _ -> created = name })
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { CollectionsScreen(model) } }
            root.all("button").single { it.textContent == "New collection" }.click()
            waitUntil { root.all("dialog input").isNotEmpty() }
            val field = root.all("dialog input").single()
            field.asDynamic().value = "Best"
            field.dispatchEvent(Event("input", EventInit(bubbles = true)))
            settle()
            root.all("dialog button[type=submit]").single().click()
            waitUntil { created != null }
            assertEquals("Best", created)
        }
}
